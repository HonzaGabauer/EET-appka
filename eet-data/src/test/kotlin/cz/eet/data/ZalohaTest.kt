package cz.eet.data

import cz.eet.data.db.EetDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.security.SecureRandom
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZalohaTest {
    private val heslo = "tajneHeslo1".toCharArray()

    private fun obsah() = ZalohaObsah(
        schema = EetDatabase.Schema.version,
        vytvoreno = Instant.parse("2027-02-01T10:00:00Z"),
        tabulky = mapOf("trzba" to Tabulka(listOf("id", "pok"), listOf(listOf("1", null), listOf("2", "ěšč;\n\"")))),
        certifikaty = listOf(CertZaloha("cert-1", byteArrayOf(1, 2, 3), "heslo p12".toCharArray())),
    )

    @Test
    fun `zasifrovani a rozsifrovani`() {
        val data = ZalohaFormat.zasifrovat(obsah(), heslo, iterace = 10_000)
        assertTrue(String(data.copyOfRange(0, 8), Charsets.US_ASCII) == "EETZALOH")
        // Citlivý obsah není v souboru čitelně.
        assertTrue(!String(data, Charsets.ISO_8859_1).contains("heslo p12"))
        val o = ZalohaFormat.rozsifrovat(data, heslo)
        assertEquals(Instant.parse("2027-02-01T10:00:00Z"), o.vytvoreno)
        assertEquals(listOf(listOf("1", null), listOf("2", "ěšč;\n\"")), o.tabulky["trzba"]!!.radky)
        assertContentEquals(byteArrayOf(1, 2, 3), o.certifikaty.single().p12)
        assertEquals("heslo p12", String(o.certifikaty.single().heslo))
    }

    @Test
    fun `spatne heslo, poskozeni a kratke heslo`() {
        val data = ZalohaFormat.zasifrovat(obsah(), heslo, iterace = 10_000, random = SecureRandom())
        assertFailsWith<ZalohaException> { ZalohaFormat.rozsifrovat(data, "jineHeslo1".toCharArray()) }
        val poskozena = data.copyOf().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }
        assertFailsWith<ZalohaException> { ZalohaFormat.rozsifrovat(poskozena, heslo) }
        // Změna hlavičky (počet iterací) je chráněná jako AAD.
        val hlavicka = data.copyOf().also { it[15] = (it[15] + 1).toByte() }
        assertFailsWith<ZalohaException> { ZalohaFormat.rozsifrovat(hlavicka, heslo) }
        assertFailsWith<ZalohaException> { ZalohaFormat.rozsifrovat("nesmysl".toByteArray(), heslo) }
        assertFailsWith<ZalohaException> { ZalohaFormat.zasifrovat(obsah(), "kratke".toCharArray()) }
    }

    @Test
    fun `databaze se obnovi vcetne typu a poradovych cisel`() {
        val clock = TestClock(Instant.parse("2027-02-01T09:15:30Z"))
        val (db1, d1) = novaDbSDriverem()
        val p1 = Pokladna(db1, clock)
        val s = p1.pridatSubjekt("Holičství", "CZ1234567890", 24, "POKL1", "CZ6508000000192000145399")
        p1.nastavitCertifikat(s, "cert-1", Instant.parse("2028-01-01T00:00:00Z"))
        val a = p1.evidovat(s, 25_050, ZpusobPlatby.HOTOVE)
        p1.stornovat(a.id)
        val zaloha = ZalohaObsah(EetDatabase.Schema.version, clock.instant(), ZalohaDb(db1, d1).export(), emptyList())
        val data = ZalohaFormat.zasifrovat(zaloha, heslo, iterace = 10_000)

        val (db2, d2) = novaDbSDriverem()
        val p2 = Pokladna(db2, clock)
        p2.pridatSubjekt("Bude smazán", "CZ00000019", 1, "A")
        ZalohaDb(db2, d2).obnovit(ZalohaFormat.rozsifrovat(data, heslo))

        assertEquals(p1.subjekty(), p2.subjekty())
        assertEquals(p1.zaObdobi(s, java.time.LocalDate.of(2027, 2, 1), java.time.LocalDate.of(2027, 2, 1)),
            p2.zaObdobi(s, java.time.LocalDate.of(2027, 2, 1), java.time.LocalDate.of(2027, 2, 1)))
        // Čísla zůstala čísly (typeof), řada pořadových čísel a AUTOINCREMENT pokračují.
        val typ = d2.executeQuery(null, "SELECT typeof(castka) || typeof(id) || typeof(storno_k) FROM trzba WHERE storno_k IS NOT NULL", { c ->
            c.next(); app.cash.sqldelight.db.QueryResult.Value(c.getString(0))
        }, 0).value
        assertEquals("integerintegerinteger", typ)
        val dalsi = p2.evidovat(s, 100, ZpusobPlatby.KARTA)
        assertEquals("3", dalsi.porad_cis)
        assertEquals(3L, dalsi.id)
    }

    @Test
    fun `obnova starsi zalohy nevrati radu poradovych cisel`() {
        val (db, d) = novaDbSDriverem()
        val p = Pokladna(db)
        val s = p.pridatSubjekt("Holičství", "CZ1234567890", 24, "POKL1")
        p.evidovat(s, 100, ZpusobPlatby.HOTOVE)
        val stara = ZalohaObsah(EetDatabase.Schema.version, Instant.now(), ZalohaDb(db, d).export(), emptyList())
        repeat(3) { p.evidovat(s, 100, ZpusobPlatby.HOTOVE) }
        ZalohaDb(db, d).obnovit(stara)
        assertEquals(1, p.trzbyDne(Pokladna.den(Instant.now())).size)
        assertEquals("5", p.evidovat(s, 100, ZpusobPlatby.HOTOVE).porad_cis)
    }

    @Test
    fun `Drive - zalozeni, prepsani a stazeni`() = runTest {
        val pozadavky = mutableListOf<String>()
        var existuje = false
        val engine = MockEngine { req ->
            assertEquals("Bearer tok", req.headers["Authorization"])
            pozadavky += "${req.method.value} ${req.url.encodedPath}"
            val json = headersOf("Content-Type", "application/json")
            when {
                req.method == HttpMethod.Get && req.url.parameters["alt"] == "media" -> respond(byteArrayOf(9, 8, 7), HttpStatusCode.OK)
                req.method == HttpMethod.Get -> {
                    assertEquals("appDataFolder", req.url.parameters["spaces"])
                    respond(if (existuje) """{"files":[{"id":"F1","modifiedTime":"2027-02-01T10:00:00.000Z","size":"3"}]}""" else """{"files":[]}""", HttpStatusCode.OK, json)
                }
                req.method == HttpMethod.Post -> {
                    assertEquals("multipart", req.url.parameters["uploadType"])
                    val telo = String(req.body.toByteArray(), Charsets.ISO_8859_1)
                    assertTrue(telo.contains(""""parents":["appDataFolder"]"""))
                    existuje = true
                    respond("""{"id":"F1","modifiedTime":"2027-02-01T10:00:00.000Z"}""", HttpStatusCode.OK, json)
                }
                req.method == HttpMethod.Patch -> {
                    assertContentEquals(byteArrayOf(4, 5), req.body.toByteArray())
                    respond("""{"id":"F1","modifiedTime":"2027-02-02T10:00:00.000Z"}""", HttpStatusCode.OK, json)
                }
                else -> error("neočekávané ${req.method}")
            }
        }
        val drive = DriveZaloha(HttpClient(engine)) { "tok" }
        assertNull(drive.najit())
        assertEquals("F1", drive.nahrat(byteArrayOf(1, 2, 3)).id)
        assertEquals(Instant.parse("2027-02-02T10:00:00Z"), drive.nahrat(byteArrayOf(4, 5)).zmeneno)
        val f = drive.najit()!!
        assertEquals(3L, f.velikost)
        assertContentEquals(byteArrayOf(9, 8, 7), drive.stahnout(f))
        assertEquals(
            listOf(
                "GET /drive/v3/files",
                "GET /drive/v3/files", "POST /upload/drive/v3/files",
                "GET /drive/v3/files", "PATCH /upload/drive/v3/files/F1",
                "GET /drive/v3/files", "GET /drive/v3/files/F1",
            ),
            pozadavky,
        )
    }

    @Test
    fun `Drive - neplatny token`() = runTest {
        val drive = DriveZaloha(HttpClient(MockEngine { respond("", HttpStatusCode.Unauthorized) })) { "x" }
        assertFailsWith<DriveAutorizaceException> { drive.najit() }
    }
}
