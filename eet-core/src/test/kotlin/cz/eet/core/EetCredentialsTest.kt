package cz.eet.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import javax.security.auth.x500.X500Principal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EetCredentialsTest {

    @Test
    fun `nacte klic a certifikat z p12`() {
        val c = TestSupport.generatedCredentials
        assertEquals("RSA", c.privateKey.algorithm)
        assertEquals(TestSupport.TEST_EIC, c.eic)
        assertEquals(EetEnvironment.PRODUCTION, c.environment)
        assertTrue(c.validTo.isAfter(c.validFrom))
    }

    @Test
    fun `spatne heslo`() {
        val e = assertFailsWith<EetCertificateException> {
            EetCredentials.fromPkcs12(TestSupport.generatedP12, "spatne".toCharArray())
        }
        assertTrue(e.message!!.contains("heslo"), e.message)
    }

    @Test
    fun `poskozeny soubor`() {
        assertFailsWith<EetCertificateException> {
            EetCredentials.fromPkcs12(byteArrayOf(1, 2, 3, 4), "x".toCharArray())
        }
    }

    @Test
    fun `eic z predmetu certifikatu`() {
        assertEquals("CZ00000019", EetCredentials.eicFromSubject(X500Principal("CN=CZ00000019, C=CZ")))
        assertEquals(
            "CZ00000019",
            EetCredentials.eicFromSubject(X500Principal("CN=CZ00000019, OID.2.5.4.13=pravnicka osoba, C=CZ")),
        )
        assertNull(EetCredentials.eicFromSubject(X500Principal("CN=Jan Novak, C=CZ")))
    }

    @Test
    fun `testovaci certifikaty playgroundu`() {
        val certs = TestSupport.playgroundCerts
        assumeTrue(certs.isNotEmpty(), "dejte CA_EET-Playground-*.p12 do certs/ nebo nastavte EET_TEST_CERTS_DIR")
        for ((name, c) in certs) {
            assertEquals(EetEnvironment.PLAYGROUND, c.environment, name)
            assertTrue(name.contains(c.eic!!), "$name vs ${c.eic}")
        }
    }
}
