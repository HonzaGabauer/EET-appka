package cz.eet.data

import cz.eet.core.EetEnvironment
import cz.eet.core.EetMessageBuilder
import cz.eet.core.TestCerts
import cz.eet.core.Trzba
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class KtorEetTransportTest {
    private val zprava = EetMessageBuilder.build(
        Trzba(TestCerts.EIC, 24, "A", "1", "2027-02-01T10:15:30+01:00", 100),
        TestCerts.credentials,
        prvniZaslani = true,
        overeni = true,
    )

    @Test
    fun `posle SOAP pozadavek a vrati odpoved`() = runTest {
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Post, req.method)
            assertEquals(EetEnvironment.PLAYGROUND.endpoint, req.url.toString())
            assertEquals("http://fs.gov.cz/eet/OdeslaniTrzby", req.headers["SOAPAction"])
            assertEquals("text/xml; charset=utf-8", req.body.contentType.toString())
            assertContentEquals(zprava.bytes, req.body.toByteArray())
            respond(
                Odpovedi.chyba(0, "Datovou zpravu evidovane trzby v overovacim modu se podarilo zpracovat"),
                HttpStatusCode.OK,
                headersOf("X-Global-Transaction-Id", "bc626a986b11ebc1"),
            )
        }
        val r = KtorEetTransport(HttpClient(engine)).odeslat(EetEnvironment.PLAYGROUND, zprava)
        val o = assertIs<EetSpojeni.Odpoved>(r)
        assertEquals(200, o.httpStatus)
        assertEquals("bc626a986b11ebc1", o.transakceId)
        assertTrue(o.telo.contains("kod=\"0\""))
    }

    @Test
    fun `HTTP 500 se vrati jako odpoved`() = runTest {
        val engine = MockEngine { respond("<html>err</html>", HttpStatusCode.InternalServerError) }
        val o = assertIs<EetSpojeni.Odpoved>(KtorEetTransport(HttpClient(engine)).odeslat(EetEnvironment.PRODUCTION, zprava))
        assertEquals(500, o.httpStatus)
    }

    @Test
    fun `sitova chyba je Selhalo`() = runTest {
        val engine = MockEngine { throw IOException("Connection refused") }
        val r = KtorEetTransport(HttpClient(engine)).odeslat(EetEnvironment.PLAYGROUND, zprava)
        assertEquals("Síťová chyba. (IOException: Connection refused)", assertIs<EetSpojeni.Selhalo>(r).popis)
    }

    @Test
    fun `offline je popsany srozumitelne`() = runTest {
        val engine = MockEngine { throw java.net.UnknownHostException("Unable to resolve host \"pg.trzbyeet.gov.cz\"") }
        val r = KtorEetTransport(HttpClient(engine)).odeslat(EetEnvironment.PLAYGROUND, zprava)
        assertTrue(assertIs<EetSpojeni.Selhalo>(r).popis.startsWith("Bez připojení k internetu"))
    }

    @Test
    fun `timeout a TLS maji vlastni popis`() {
        assertTrue(KtorEetTransport.popisSelhani(java.net.SocketTimeoutException("read")).startsWith("Server EET neodpověděl včas."))
        assertTrue(KtorEetTransport.popisSelhani(IOException("x", javax.net.ssl.SSLHandshakeException("hs"))).startsWith("Chyba zabezpečeného"))
        assertTrue(KtorEetTransport.popisSelhani(java.net.ConnectException("refused")).startsWith("Server EET nelze kontaktovat."))
    }
}
