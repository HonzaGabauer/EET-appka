package cz.eet.data

import cz.eet.core.EetEnvironment
import cz.eet.core.EetZprava
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import kotlinx.coroutines.CancellationException

/** Výsledek jednoho HTTP pokusu – bez výkladu obsahu (ten dělá [cz.eet.core.EetResponseParser]). */
public sealed class EetSpojeni {
    public data class Odpoved(val httpStatus: Int, val telo: String, val transakceId: String?) : EetSpojeni()

    /** Odpověď nepřišla (offline, DNS, timeout, TLS…). Zprávu je třeba poslat znovu. */
    public data class Selhalo(val popis: String) : EetSpojeni()
}

/** Odeslání podepsané zprávy na bránu EET. */
public fun interface EetTransport {
    public suspend fun odeslat(prostredi: EetEnvironment, zprava: EetZprava): EetSpojeni
}

/**
 * Transport přes Ktor. Engine dodá platforma (OkHttp na Androidu, Java na desktopu) včetně
 * timeoutů; SOAP 1.1 přes HTTPS, HTTP/1.1.
 */
public class KtorEetTransport(private val client: HttpClient) : EetTransport {
    override suspend fun odeslat(prostredi: EetEnvironment, zprava: EetZprava): EetSpojeni = try {
        val response = client.post(prostredi.endpoint) {
            header("SOAPAction", EetEnvironment.SOAP_ACTION)
            header(HttpHeaders.Accept, "text/xml")
            setBody(ByteArrayContent(zprava.bytes, ContentType.parse(EetEnvironment.CONTENT_TYPE)))
        }
        EetSpojeni.Odpoved(response.status.value, response.bodyAsText(Charsets.UTF_8), response.headers["X-Global-Transaction-Id"])
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        EetSpojeni.Selhalo("${e::class.simpleName}: ${e.message ?: "bez popisu"}")
    }
}
