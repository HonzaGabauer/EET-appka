package cz.eet.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EetResponseParserTest {

    private fun envelope(odpoved: String) =
        """<?xml version="1.0" encoding="UTF-8"?>
        |<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
        |<soapenv:Header/>
        |<soapenv:Body>$odpoved</soapenv:Body>
        |</soapenv:Envelope>""".trimMargin()

    private fun ns(inner: String) = """<tns:Odpoved xmlns:tns="http://fs.gov.cz/eet/schema/v4">$inner</tns:Odpoved>"""

    private fun assertXsdValid(odpoved: String) =
        TestSupport.validateAgainstXsd(TestSupport.parse(odpoved).documentElement)

    @Test
    fun `potvrzeni z produkce`() {
        val o = ns(
            """<tns:Hlavicka uuid_zpravy="123e4567-e89b-42d3-a456-426655440000" dat_prij="2027-03-04T18:25:21+01:00"/>
              <tns:Potvrzeni pok="987a6be5-6af5-44f3-b4fc-987654321000-02"/>""",
        )
        assertXsdValid(o)
        val r = assertIs<EetOdpoved.Potvrzeni>(EetResponseParser.parse(envelope(o)))
        assertEquals("987a6be5-6af5-44f3-b4fc-987654321000-02", r.pok)
        assertEquals(false, r.test)
        assertEquals("123e4567-e89b-42d3-a456-426655440000", r.uuidZpravy)
        assertEquals("2027-03-04T18:25:21+01:00", r.datPrij)
        assertTrue(r.varovani.isEmpty())
        assertEquals(EetVysledek.POTVRZENO, r.vysledek)
    }

    @Test
    fun `potvrzeni z playgroundu s varovanimi`() {
        val o = ns(
            """<tns:Hlavicka uuid_zpravy="123e4567-e89b-42d3-a456-426655440000" dat_prij="2027-03-04T18:25:21+01:00"/>
              <tns:Potvrzeni pok="987a6be5-6af5-44f3-b4fc-987654321000-ff" test="true"/>
              <tns:Varovani kod_varov="1">
                 EIC poplatnika v datove zprave se neshoduje s EIC
                 v certifikatu
              </tns:Varovani>
              <tns:Varovani kod_varov="2">Chybny format EIC poverujiciho poplatnika</tns:Varovani>""",
        )
        assertXsdValid(o)
        val r = assertIs<EetOdpoved.Potvrzeni>(EetResponseParser.parse(envelope(o)))
        assertTrue(r.test)
        assertTrue(r.pok.endsWith("-ff"))
        assertEquals(
            listOf(
                EetVarovani(1, "EIC poplatnika v datove zprave se neshoduje s EIC v certifikatu"),
                EetVarovani(2, "Chybny format EIC poverujiciho poplatnika"),
            ),
            r.varovani,
        )
        assertEquals(EetVysledek.POTVRZENO, r.vysledek)
    }

    @Test
    fun `overovaci rezim kod 0`() {
        val o = ns(
            """<tns:Hlavicka uuid_zpravy="123e4567-e89b-42d3-a456-426655440000" dat_odmit="2027-03-04T18:25:21+01:00"/>
              <tns:Chyba kod="0" test="true">Datovou zpravu evidovane trzby v overovacim modu se podarilo zpracovat</tns:Chyba>
              <tns:Varovani kod_varov="1">EIC poplatnika v datove zprave se neshoduje s EIC v certifikatu</tns:Varovani>""",
        )
        assertXsdValid(o)
        val r = assertIs<EetOdpoved.Chyba>(EetResponseParser.parse(envelope(o)))
        assertEquals(0, r.kod)
        assertTrue(r.test)
        assertEquals(1, r.varovani.single().kod)
        assertEquals(EetVysledek.OVERENO, r.vysledek)
    }

    @Test
    fun `docasna chyba -1 znamena poslat znovu`() {
        val o = ns(
            """<tns:Hlavicka dat_odmit="2027-03-04T18:25:21+01:00"/>
              <tns:Chyba kod="-1">
            Docasna technicka chyba zpracovani - odeslete prosim
            datovou zpravu pozdeji
            </tns:Chyba>""",
        )
        assertXsdValid(o)
        val r = assertIs<EetOdpoved.Chyba>(EetResponseParser.parse(envelope(o)))
        assertEquals(-1, r.kod)
        assertEquals("Docasna technicka chyba zpracovani - odeslete prosim datovou zpravu pozdeji", r.text)
        assertEquals("2027-03-04T18:25:21+01:00", r.datOdmit)
        assertEquals(EetVysledek.OPAKOVAT, r.vysledek)
    }

    @Test
    fun `trvale chyby`() {
        for (kod in listOf(2, 3, 4, 6, 7, 8)) {
            val o = ns("""<tns:Hlavicka dat_odmit="2027-03-04T18:25:21+01:00"/><tns:Chyba kod="$kod" test="true">x</tns:Chyba>""")
            val r = assertIs<EetOdpoved.Chyba>(EetResponseParser.parse(envelope(o)))
            assertEquals(kod, r.kod)
            assertEquals(EetVysledek.ODMITNUTO, r.vysledek)
        }
    }

    @Test
    fun `jiny prefix jmenneho prostoru`() {
        val xml = envelope(
            """<eet:Odpoved xmlns:eet="http://fs.gov.cz/eet/schema/v4"><eet:Hlavicka/>""" +
                """<eet:Potvrzeni pok="987a6be5-6af5-44f3-b4fc-987654321000-02" test="1"/></eet:Odpoved>""",
        )
        val r = assertIs<EetOdpoved.Potvrzeni>(EetResponseParser.parse(xml))
        assertTrue(r.test)
    }

    @Test
    fun `neplatny POK se nebere jako potvrzeni`() {
        val o = ns("""<tns:Hlavicka/><tns:Potvrzeni pok="nesmysl"/>""")
        val r = assertIs<EetOdpoved.Neplatna>(EetResponseParser.parse(envelope(o)))
        assertEquals(EetVysledek.OPAKOVAT, r.vysledek)
    }

    @Test
    fun `SOAP Fault`() {
        val xml = envelope(
            """<soapenv:Fault><faultcode>soapenv:Server</faultcode><faultstring>Internal  error</faultstring></soapenv:Fault>""",
        )
        val r = assertIs<EetOdpoved.Neplatna>(EetResponseParser.parse(xml))
        assertEquals("SOAP Fault: Internal error", r.duvod)
    }

    @Test
    fun `nesmysl a DOCTYPE`() {
        assertIs<EetOdpoved.Neplatna>(EetResponseParser.parse("<html>Bad gateway"))
        assertIs<EetOdpoved.Neplatna>(EetResponseParser.parse(""))
        assertIs<EetOdpoved.Neplatna>(
            EetResponseParser.parse(
                """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><x>&e;</x>""",
            ),
        )
        assertIs<EetOdpoved.Neplatna>(EetResponseParser.parse(envelope("<foo/>")))
    }

    @Test
    fun `POK koncici -ff je testovaci i bez atributu test`() {
        val o = ns(
            """<tns:Hlavicka uuid_zpravy="123e4567-e89b-42d3-a456-426655440000" dat_prij="2027-03-04T18:25:21+01:00"/>
              <tns:Potvrzeni pok="987a6be5-6af5-44f3-b4fc-987654321000-ff"/>""",
        )
        assertEquals(true, assertIs<EetOdpoved.Potvrzeni>(EetResponseParser.parse(envelope(o))).test)
    }
}
