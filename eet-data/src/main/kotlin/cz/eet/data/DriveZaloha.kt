package cz.eet.data

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import java.io.ByteArrayOutputStream
import java.time.Instant

/**
 * Záloha uložená na Google Drive. [zarizeni] = popis zařízení, které ji nahrálo (null u záloh
 * starších verzí appky); [idZarizeni] = náhodné id instalace, podle kterého se drží historie.
 */
public data class DriveSoubor(
    val id: String,
    val zmeneno: Instant?,
    val velikost: Long?,
    val zarizeni: String? = null,
    val idZarizeni: String? = null,
)

/** Odmítnutý přístupový token – uživatel musí appce znovu povolit přístup k Drive. */
public class DriveAutorizaceException(message: String) : Exception(message)

/**
 * Záloha v Google Drive, ve skryté složce appky `appDataFolder` (scope `drive.appdata`): appka
 * nevidí ostatní soubory uživatele a uživatel tuto složku v Drive neprochází.
 *
 * Každá záloha je nový soubor [NAZEV] (stejný název jako dřív, takže starší zálohy zůstávají
 * vidět). Po úspěšném nahrání se smažou nejstarší zálohy **téhož zařízení** nad [HISTORIE] –
 * dva telefony na jednom účtu si zálohy navzájem nemažou. Nejdřív nahrát, pak mazat: když nahrání
 * selže, nic se nesmaže.
 *
 * [token] dodá platforma (Android: Google Identity AuthorizationClient).
 */
public class DriveZaloha(private val http: HttpClient, private val token: suspend () -> String) {

    /** Všechny zálohy na účtu, nejnovější napřed. */
    public suspend fun seznam(): List<DriveSoubor> {
        val r = http.get("$API/files") {
            auth()
            parameter("spaces", "appDataFolder")
            parameter("q", "name = '$NAZEV' and trashed = false")
            parameter("orderBy", "modifiedTime desc")
            parameter("pageSize", "100")
            parameter("fields", "files(id,modifiedTime,size,description,appProperties)")
        }
        val telo = zkontrolovat(r, "zjistit zálohy").bodyAsText()
        return objektyPole(telo, "files").mapNotNull(::soubor).sortedByDescending { it.zmeneno ?: Instant.EPOCH }
    }

    /**
     * Objekty v poli [klic] odpovědi JSON jako text (bez knihovny na JSON): sleduje hloubku
     * závorek mimo řetězce, takže nevadí vnořený `appProperties` ani pořadí polí.
     */
    internal fun objektyPole(json: String, klic: String): List<String> {
        val start = Regex("\"${klic}\"\\s*:\\s*\\[").find(json)?.range?.last ?: return emptyList()
        val out = mutableListOf<String>()
        var hloubka = 0
        var zacatek = -1
        var vRetezci = false
        var i = start + 1
        while (i < json.length) {
            val c = json[i]
            when {
                vRetezci && c == '\\' -> i++
                c == '"' -> vRetezci = !vRetezci
                vRetezci -> Unit
                c == '{' -> { if (hloubka == 0) zacatek = i; hloubka++ }
                c == '}' -> { hloubka--; if (hloubka == 0) out += json.substring(zacatek, i + 1) }
                c == ']' && hloubka == 0 -> return out
            }
            i++
        }
        return out
    }

    /** Nejnovější záloha (kterékoli zařízení), nebo null. */
    public suspend fun najit(): DriveSoubor? = seznam().firstOrNull()

    /**
     * Nahraje zálohu jako nový soubor a pak smaže nejstarší zálohy tohoto zařízení nad [HISTORIE].
     * Chyba mazání starých záloh nevadí (smažou se příště).
     */
    public suspend fun nahrat(data: ByteArray, zarizeni: String = "", idZarizeni: String = ""): DriveSoubor {
        val hranice = "eet-zaloha-hranice"
        val metadata = """{"name":"$NAZEV","parents":["appDataFolder"],"description":"${json(zarizeni)}",""" +
            """"appProperties":{"zarizeni":"${json(idZarizeni)}"}}"""
        val telo = ByteArrayOutputStream().apply {
            write("--$hranice\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n".toByteArray())
            write("--$hranice\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
            write(data)
            write("\r\n--$hranice--\r\n".toByteArray())
        }.toByteArray()
        val r = http.post("$UPLOAD/files") {
            auth()
            parameter("uploadType", "multipart")
            parameter("fields", "id,modifiedTime,size")
            setBody(ByteArrayContent(telo, ContentType.parse("multipart/related; boundary=$hranice")))
        }
        val json = zkontrolovat(r, "nahrát zálohu").bodyAsText()
        val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?: throw ZalohaException("Google Drive nevrátil id souboru.")
        val zmeneno = Regex("\"modifiedTime\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val nova = DriveSoubor(id, zmeneno, data.size.toLong(), zarizeni, idZarizeni)
        runCatching { uklidit(nova) }
        return nova
    }

    /** Smaže nejstarší zálohy zařízení [nova] nad [HISTORIE]; nová záloha se nikdy nesmaže. */
    private suspend fun uklidit(nova: DriveSoubor) {
        val moje = seznam().filter { it.idZarizeni.orEmpty() == nova.idZarizeni.orEmpty() && it.id != nova.id }
        moje.drop(HISTORIE - 1).forEach { stary ->
            val r = http.delete("$API/files/${stary.id}") { auth() }
            if (r.status.value !in 200..299 && r.status.value != 404) zkontrolovat(r, "smazat starou zálohu")
        }
    }

    private fun soubor(o: String): DriveSoubor? {
        val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(o)?.groupValues?.get(1) ?: return null
        val zmeneno = Regex("\"modifiedTime\"\\s*:\\s*\"([^\"]+)\"").find(o)?.groupValues?.get(1)
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val velikost = Regex("\"size\"\\s*:\\s*\"?([0-9]+)").find(o)?.groupValues?.get(1)?.toLongOrNull()
        val popis = Regex("\"description\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(o)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
        val idZar = Regex("\"zarizeni\"\\s*:\\s*\"([^\"]*)\"").find(o)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
        return DriveSoubor(id, zmeneno, velikost, popis?.replace("\\\"", "\""), idZar)
    }

    private fun json(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").filter { it >= ' ' }

    public suspend fun stahnout(soubor: DriveSoubor): ByteArray {
        val r = http.get("$API/files/${soubor.id}") {
            auth()
            parameter("alt", "media")
        }
        return zkontrolovat(r, "stáhnout zálohu").bodyAsBytes()
    }

    private suspend fun HttpRequestBuilder.auth() {
        header(HttpHeaders.Authorization, "Bearer ${token()}")
    }

    private suspend fun zkontrolovat(r: HttpResponse, co: String): HttpResponse {
        when (r.status.value) {
            in 200..299 -> return r
            401 -> throw DriveAutorizaceException("Přístup ke Google Drive vypršel – povolte ho znovu.")
            403 -> throw ZalohaException("Google Drive odmítl požadavek (${r.bodyAsText().take(200)}).")
            else -> throw ZalohaException("Nepodařilo se $co na Google Drive (HTTP ${r.status.value}).")
        }
    }

    public companion object {
        public const val NAZEV: String = "eet-zaloha.bin"

        /** Kolik posledních úspěšných záloh jednoho zařízení se na Drive drží. */
        public const val HISTORIE: Int = 7
        public const val SCOPE: String = "https://www.googleapis.com/auth/drive.appdata"
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    }
}
