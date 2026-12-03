package cz.eet.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.time.Instant
import java.util.UUID
import javax.xml.crypto.dsig.XMLSignature
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class EetMessageBuilderTest {
    private val creds get() = TestSupport.generatedCredentials

    private val trzba = Trzba(
        eicPopl = TestSupport.TEST_EIC,
        idJednotky = 303,
        idPokl = "Pokladna-1",
        poradCis = "2027/0001",
        datTrzby = EetFormat.dateTime(Instant.parse("2027-02-01T09:15:30Z")),
        celkTrzbaHalere = 25_000,
    )

    private val uuid = UUID.fromString("3f1c2a5e-8b7d-4c1e-9a2b-1234567890ab")
    private val now = Instant.parse("2027-02-01T09:15:31Z")

    @Test
    fun `body ma presne kanonickou podobu`() {
        val zprava = EetMessageBuilder.build(trzba, creds, prvniZaslani = true, uuidZpravy = uuid, datOdesl = now)
        val expectedBody =
            "<soap:Body xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "xmlns:wsu=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\" " +
                "wsu:Id=\"Body-$uuid\">" +
                "<eet:Trzba xmlns:eet=\"http://fs.gov.cz/eet/schema/v4\">" +
                "<eet:Hlavicka dat_odesl=\"2027-02-01T10:15:31+01:00\" prvni_zaslani=\"true\" uuid_zpravy=\"$uuid\"></eet:Hlavicka>" +
                "<eet:Data celk_trzba=\"250.00\" dat_trzby=\"2027-02-01T10:15:30+01:00\" eic_popl=\"CZ1234567890\" " +
                "id_jednotky=\"303\" id_pokl=\"Pokladna-1\" porad_cis=\"2027/0001\"></eet:Data>" +
                "</eet:Trzba></soap:Body>"
        assertContains(zprava.xml, expectedBody)
        assertEquals("2027-02-01T10:15:31+01:00", zprava.datOdesl)
        assertTrue(zprava.xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?><soap:Envelope"))
    }

    @Test
    fun `podpis overi nezavisla implementace XML-DSig z JDK`() {
        val zprava = EetMessageBuilder.build(trzba, creds, prvniZaslani = true)
        val r = TestSupport.verifyWithJdk(zprava.xml)
        assertTrue(r.referenceValid, "digest soap:Body nesedí")
        assertTrue(r.valid, "podpis SignedInfo nesedí")
        assertEquals(creds.certificate, r.certificate)
    }

    @Test
    fun `nase kanonicka podoba Body je shodna s exc-c14n z JDK`() {
        val zprava = EetMessageBuilder.build(trzba, creds, prvniZaslani = false, overeni = true, uuidZpravy = uuid, datOdesl = now)
        val r = TestSupport.verifyWithJdk(zprava.xml)
        val body = zprava.xml.substring(zprava.xml.indexOf("<soap:Body"), zprava.xml.indexOf("</soap:Envelope>"))
        assertEquals(body, r.canonicalBody)
    }

    @Test
    fun `zmena dat po podpisu se pozna`() {
        val zprava = EetMessageBuilder.build(trzba, creds, prvniZaslani = true)
        val tampered = zprava.xml.replace("celk_trzba=\"250.00\"", "celk_trzba=\"25.00\"")
        assertNotEquals(zprava.xml, tampered)
        val r = TestSupport.verifyWithJdk(tampered)
        assertFalse(r.referenceValid)
        assertFalse(r.valid)
    }

    @Test
    fun `podepsana je jen Body a v hlavicce neni Timestamp ani WS-Addressing`() {
        val doc = TestSupport.parse(EetMessageBuilder.build(trzba, creds, prvniZaslani = true).xml)
        val refs = doc.getElementsByTagNameNS(XMLSignature.XMLNS, "Reference")
        assertEquals(1, refs.length)
        assertEquals(0, doc.getElementsByTagNameNS("*", "Timestamp").length)
        assertEquals(0, doc.getElementsByTagNameNS("http://www.w3.org/2005/08/addressing", "*").length)
    }

    @Test
    fun `zprava vyhovuje XSD vcetne volitelnych polozek`() {
        val minimal = EetMessageBuilder.build(trzba, creds, prvniZaslani = true)
        TestSupport.validateTrzbaAgainstXsd(minimal.xml)

        val full = trzba.copy(
            eicPoverujiciho = "CZ00000019",
            povereniVicePopl = true,
            celkTrzbaHalere = -1,
            urcenoCerpZuctHalere = 2_500,
            cerpZuctHalere = 30_200,
        )
        TestSupport.validateTrzbaAgainstXsd(EetMessageBuilder.build(full, creds, prvniZaslani = false, overeni = true).xml)
    }

    @Test
    fun `kazde sestaveni ma nove uuid_zpravy`() {
        val a = EetMessageBuilder.build(trzba, creds, prvniZaslani = true)
        val b = EetMessageBuilder.build(trzba, creds, prvniZaslani = false)
        assertNotEquals(a.uuidZpravy, b.uuidZpravy)
        assertEquals(4, a.uuidZpravy.version())
    }

    @Test
    fun `zprava se vejde do limitu 12 kB`() {
        val zprava = EetMessageBuilder.build(trzba.copy(eicPoverujiciho = "CZ00000019", urcenoCerpZuctHalere = 1, cerpZuctHalere = 1), creds, true, true)
        assertTrue(zprava.bytes.size < EetMessageBuilder.MAX_MESSAGE_BYTES, "${zprava.bytes.size} B")
        assertTrue(zprava.bytes.size < 6_000, "běžná zpráva má mít kolem 4 kB, má ${zprava.bytes.size} B")
    }

    @Test
    fun `prilis velka zprava je odmitnuta`() {
        EetMessageBuilder.checkSize("x".repeat(EetMessageBuilder.MAX_MESSAGE_BYTES))
        assertFailsWith<EetValidationException> { EetMessageBuilder.checkSize("x".repeat(EetMessageBuilder.MAX_MESSAGE_BYTES + 1)) }
        // počítají se bajty UTF-8, ne znaky
        assertFailsWith<EetValidationException> { EetMessageBuilder.checkSize("č".repeat(EetMessageBuilder.MAX_MESSAGE_BYTES / 2 + 1)) }
    }

    @Test
    fun `neplatna data jsou odmitnuta pred podpisem`() {
        val bad = listOf(
            trzba.copy(eicPopl = "1234567890"),
            trzba.copy(eicPopl = "CZ1234"),
            trzba.copy(idJednotky = 0),
            trzba.copy(idPokl = ""),
            trzba.copy(idPokl = "Pokladna č. 1"),
            trzba.copy(idPokl = "x".repeat(21)),
            trzba.copy(poradCis = "x".repeat(26)),
            trzba.copy(poradCis = "a<b"),
            trzba.copy(datTrzby = "2027-02-01T10:15:30.123+01:00"),
            trzba.copy(datTrzby = "2027-02-01 10:15:30"),
            trzba.copy(celkTrzbaHalere = 10_000_000_000),
            trzba.copy(eicPoverujiciho = "CZ1"),
        )
        for (t in bad) {
            assertFailsWith<EetValidationException>(t.toString()) { EetMessageBuilder.build(t, creds, true) }
        }
    }

    @Test
    fun `identita trzby`() {
        assertEquals("CZ1234567890|303|Pokladna-1|2027/0001|2027-02-01T10:15:30+01:00|250.00", trzba.identita)
    }

    @Test
    fun `ukazkova zprava FS projde overenim JDK - kontrola testovaciho nastroje`() {
        // Ověřujeme, že náš ověřovací nástroj (JDK) funguje na reálné podepsané zprávě od FS.
        val sample = java.io.File(TestSupport.specDir, "CZ00000019.eet.v4.req.xml")
        assumeTrue(sample.exists(), "chybí docs/spec/CZ00000019.eet.v4.req.xml")
        val r = TestSupport.verifyWithJdk(sample.readText())
        assertTrue(r.valid)
        TestSupport.validateTrzbaAgainstXsd(sample.readText())
    }

    @Test
    fun `podpis testovacimi certifikaty playgroundu`() {
        val certs = TestSupport.playgroundCerts
        assumeTrue(certs.isNotEmpty(), "dejte CA_EET-Playground-*.p12 do certs/ nebo nastavte EET_TEST_CERTS_DIR")
        for ((name, c) in certs) {
            assertEquals(EetEnvironment.PLAYGROUND, c.environment, name)
            val eic = c.eic ?: error("$name: certifikát bez EIČ v CN")
            val zprava = EetMessageBuilder.build(trzba.copy(eicPopl = eic), c, prvniZaslani = true, overeni = true)
            val r = TestSupport.verifyWithJdk(zprava.xml)
            assertTrue(r.valid, name)
            TestSupport.validateTrzbaAgainstXsd(zprava.xml)
            assertTrue(zprava.bytes.size < EetMessageBuilder.MAX_MESSAGE_BYTES, "$name: ${zprava.bytes.size} B")
        }
    }
}
