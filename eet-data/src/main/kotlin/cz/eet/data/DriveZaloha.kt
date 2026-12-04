package cz.eet.data

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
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

/** Informace o záloze uložené na Google Drive. */
public data class DriveSoubor(val id: String, val zmeneno: Instant?, val velikost: Long?)

/** Odmítnutý přístupový token – uživatel musí appce znovu povolit přístup k Drive. */
public class DriveAutorizaceException(message: String) : Exception(message)

/**
 * Záloha v Google Drive, ve skryté složce appky `appDataFolder` (scope `drive.appdata`): appka
 * nevidí ostatní soubory uživatele a uživatel tuto složku v Drive neprochází. Jeden soubor
 * [NAZEV], při každé záloze přepsaný.
 *
 * [token] dodá platforma (Android: Google Identity AuthorizationClient).
 */
public class DriveZaloha(private val http: HttpClient, private val token: suspend () -> String) {

    public suspend fun najit(): DriveSoubor? {
        val r = http.get("$API/files") {
            auth()
            parameter("spaces", "appDataFolder")
            parameter("q", "name = '$NAZEV' and trashed = false")
            parameter("orderBy", "modifiedTime desc")
            parameter("pageSize", "1")
            parameter("fields", "files(id,modifiedTime,size)")
        }
        val telo = zkontrolovat(r, "zjistit zálohu").bodyAsText()
        val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(telo)?.groupValues?.get(1) ?: return null
        val zmeneno = Regex("\"modifiedTime\"\\s*:\\s*\"([^\"]+)\"").find(telo)?.groupValues?.get(1)
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val velikost = Regex("\"size\"\\s*:\\s*\"?([0-9]+)").find(telo)?.groupValues?.get(1)?.toLongOrNull()
        return DriveSoubor(id, zmeneno, velikost)
    }

    /** Nahraje zálohu – přepíše existující soubor, nebo založí nový. */
    public suspend fun nahrat(data: ByteArray): DriveSoubor {
        val existujici = najit()
        val r = if (existujici != null) {
            http.patch("$UPLOAD/files/${existujici.id}") {
                auth()
                parameter("uploadType", "media")
                parameter("fields", "id,modifiedTime,size")
                setBody(ByteArrayContent(data, ContentType.Application.OctetStream))
            }
        } else {
            val hranice = "eet-zaloha-hranice"
            val metadata = """{"name":"$NAZEV","parents":["appDataFolder"]}"""
            val telo = ByteArrayOutputStream().apply {
                write("--$hranice\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n".toByteArray())
                write("--$hranice\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
                write(data)
                write("\r\n--$hranice--\r\n".toByteArray())
            }.toByteArray()
            http.post("$UPLOAD/files") {
                auth()
                parameter("uploadType", "multipart")
                parameter("fields", "id,modifiedTime,size")
                setBody(ByteArrayContent(telo, ContentType.parse("multipart/related; boundary=$hranice")))
            }
        }
        val json = zkontrolovat(r, "nahrát zálohu").bodyAsText()
        val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?: throw ZalohaException("Google Drive nevrátil id souboru.")
        val zmeneno = Regex("\"modifiedTime\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
        return DriveSoubor(id, zmeneno, data.size.toLong())
    }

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
        public const val SCOPE: String = "https://www.googleapis.com/auth/drive.appdata"
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    }
}
