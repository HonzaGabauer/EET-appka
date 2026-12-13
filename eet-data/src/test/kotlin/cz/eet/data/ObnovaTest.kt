package cz.eet.data

import cz.eet.core.TestCerts
import cz.eet.data.db.EetDatabase
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Obnova zálohy: dopad na data v telefonu, ověření před změnou, atomičnost s certifikáty. */
class ObnovaTest {
    private val clock = TestClock(Instant.parse("2027-02-01T09:15:30Z"))

    /** Úložiště certifikátů v paměti; [selhatPri] = alias, jehož uložení selže. */
    private class Uloziste(vararg puvodni: String) : UlozisteCertifikatu {
        val certy = puvodni.associateWith { byteArrayOf(9) }.toMutableMap()
        var selhatPri: String? = null
        override fun aliasy(): Set<String> = certy.keys.toSet()
        override fun ulozit(certifikat: CertZaloha) {
            if (certifikat.alias == selhatPri) throw java.io.IOException("plný disk")
            certy[certifikat.alias] = certifikat.p12
        }
        override fun smazat(alias: String) { certy.remove(alias) }
    }

    private fun cert(alias: String) = CertZaloha(alias, TestCerts.p12, TestCerts.PASSWORD.toCharArray())

    /** Telefon se subjektem s certifikátem „cert-a“ a jednou odeslanou tržbou; vrací zálohu. */
    private fun zalohaZTelefonu(): Triple<ZalohaObsah, Long, Pair<EetDatabase, app.cash.sqldelight.db.SqlDriver>> {
        val dd = novaDbSDriverem()
        val p = Pokladna(dd.first, clock)
        val s = p.pridatSubjekt("Holičství", TestCerts.EIC, 24, "POKL1")
        p.nastavitCertifikat(s, "cert-a", Instant.parse("2028-01-01T00:00:00Z"))
        val t = p.evidovat(s, 100, ZpusobPlatby.HOTOVE)
        dd.first.trzbaQueries.oznacitOdeslano("987a6be5-6af5-44f3-b4fc-987654321000-02", 0, null, t.id)
        val obsah = ZalohaObsah(EetDatabase.Schema.version, clock.instant(), ZalohaDb(dd.first, dd.second).export(), listOf(cert("cert-a")))
        return Triple(obsah, s, dd)
    }

    private fun stav(db: EetDatabase) = db.subjektQueries.vsechny().executeAsList() to db.trzbaQueries.vsechny().executeAsList()

    @Test
    fun `dopad - trzby vznikle po zaloze vcetne neodeslanych`() {
        val (zaloha, s, dd) = zalohaZTelefonu()
        val (db, d) = dd
        val p = Pokladna(db, clock)
        assertEquals(DopadObnovy(0, 0, emptyList()), ZalohaDb(db, d, clock).dopad(zaloha))

        clock.posun(Duration.ofHours(1))
        val odeslana = p.evidovat(s, 200, ZpusobPlatby.HOTOVE)
        db.trzbaQueries.oznacitOdeslano("987a6be5-6af5-44f3-b4fc-987654321001-02", 0, null, odeslana.id)
        p.evidovat(s, 300, ZpusobPlatby.KARTA)                       // čeká
        val odmitnuta = p.evidovat(s, 400, ZpusobPlatby.HOTOVE)
        db.trzbaQueries.oznacitChybu("kód 6", 6, null, odmitnuta.id)  // odmítnutá
        p.pridatUkazku().let { p.evidovat(it, 100, ZpusobPlatby.HOTOVE) } // ukázka se nepočítá

        assertEquals(DopadObnovy(3, 2, emptyList()), ZalohaDb(db, d, clock).dopad(zaloha))
    }

    @Test
    fun `dopad - tataz trzba se stejnou identitou neni navic`() {
        val (zaloha, _, dd) = zalohaZTelefonu()
        // Na jiném telefonu je z téže zálohy obnovená stejná tržba (jiný stav, stejná identita).
        val (db2, d2) = novaDbSDriverem()
        ZalohaDb(db2, d2, clock).obnovit(zaloha)
        db2.trzbaQueries.vsechny().executeAsList().forEach { db2.trzbaQueries.oznacitChybu("x", 8, null, it.id) }
        assertEquals(0, ZalohaDb(db2, d2, clock).dopad(zaloha).trzebNavic)
        assertEquals(1, dd.first.trzbaQueries.vsechny().executeAsList().size)
    }

    @Test
    fun `obnova na novem zarizeni ulozi certifikaty a smaze nepouzite`() {
        val (zaloha, s, _) = zalohaZTelefonu()
        val (db, d) = novaDbSDriverem()
        val u = Uloziste("cert-stary")
        assertEquals(listOf("Holičství"), ZalohaDb(db, d, clock).obnovitVse(zaloha, u))
        assertEquals(setOf("cert-a"), u.aliasy())
        assertEquals("cert-a", db.subjektQueries.podleId(s).executeAsOne().cert_alias)
    }

    @Test
    fun `selhani ulozeni certifikatu nezmeni data ani certifikaty`() {
        val (zaloha0, _, _) = zalohaZTelefonu()
        val zaloha = ZalohaObsah(zaloha0.schema, zaloha0.vytvoreno, zaloha0.tabulky, listOf(cert("cert-a"), cert("cert-b")))
        val (db, d) = novaDbSDriverem()
        Pokladna(db, clock).pridatSubjekt("Původní", "CZ00000019", 1, "A").also { Pokladna(db).nastavitCertifikat(it, "cert-stary", null) }
        val pred = stav(db)
        val u = Uloziste("cert-stary").apply { selhatPri = "cert-b" }

        assertFailsWith<ZalohaException> { ZalohaDb(db, d, clock).obnovitVse(zaloha, u) }
        assertEquals(pred, stav(db))
        assertEquals(setOf("cert-stary"), u.aliasy()) // přidaný cert-a se uklidil
    }

    @Test
    fun `selhani databaze pri obnove vrati certifikaty a necha data`() {
        val (zaloha0, _, _) = zalohaZTelefonu()
        // Poškozená tabulka: tržba odkazuje na neexistující subjekt → cizí klíč selže uprostřed transakce.
        val t = zaloha0.tabulky.getValue("trzba")
        val iSubj = t.sloupce.indexOf("subjekt_id")
        val spatna = Tabulka(t.sloupce, t.radky.map { r -> r.toMutableList().also { it[iSubj] = "999" } })
        val zaloha = ZalohaObsah(zaloha0.schema, zaloha0.vytvoreno, zaloha0.tabulky + ("trzba" to spatna), zaloha0.certifikaty)
        val (db, d) = novaDbSDriverem()
        val p = Pokladna(db, clock)
        val s = p.pridatSubjekt("Původní", "CZ00000019", 1, "A")
        p.nastavitCertifikat(s, "cert-stary", null)
        p.evidovat(s, 100, ZpusobPlatby.HOTOVE)
        db.vseOdeslano()
        val pred = stav(db)
        val u = Uloziste("cert-stary")

        val e = assertFailsWith<ZalohaException> { ZalohaDb(db, d, clock).obnovitVse(zaloha, u) }
        assertContains(e.message!!, "beze změny")
        assertEquals(pred, stav(db))
        assertEquals(setOf("cert-stary"), u.aliasy())
    }

    @Test
    fun `poskozena nebo neuplna zaloha se odmitne pred jakoukoli zmenou`() {
        val (zaloha, _, _) = zalohaZTelefonu()
        val (db, d) = novaDbSDriverem()
        Pokladna(db, clock).pridatSubjekt("Původní", "CZ00000019", 1, "A")
        val pred = stav(db)
        val u = Uloziste("cert-stary")
        val zdb = ZalohaDb(db, d, clock)

        val bezTrzeb = ZalohaObsah(zaloha.schema, zaloha.vytvoreno, zaloha.tabulky - "trzba", zaloha.certifikaty)
        assertContains(assertFailsWith<ZalohaException> { zdb.obnovitVse(bezTrzeb, u) }.message!!, "neúplná")
        val spatnyCert = ZalohaObsah(zaloha.schema, zaloha.vytvoreno, zaloha.tabulky, listOf(CertZaloha("cert-a", TestCerts.p12, "spatne".toCharArray())))
        assertContains(assertFailsWith<ZalohaException> { zdb.obnovitVse(spatnyCert, u) }.message!!, "Certifikát")
        val novejsi = ZalohaObsah(EetDatabase.Schema.version + 1, zaloha.vytvoreno, zaloha.tabulky, zaloha.certifikaty)
        assertContains(assertFailsWith<ZalohaException> { zdb.obnovitVse(novejsi, u) }.message!!, "novější verze")

        assertEquals(pred, stav(db))
        assertEquals(setOf("cert-stary"), u.aliasy())
    }

    @Test
    fun `chybejici certifikat v zaloze - subjekt zustane bez certifikatu`() {
        val (zaloha0, s, _) = zalohaZTelefonu()
        val zaloha = ZalohaObsah(zaloha0.schema, zaloha0.vytvoreno, zaloha0.tabulky, emptyList())
        val (db, d) = novaDbSDriverem()
        val zdb = ZalohaDb(db, d, clock)
        assertEquals(listOf("Holičství"), zdb.dopad(zaloha).bezCertifikatu)
        zdb.obnovitVse(zaloha, Uloziste())
        assertNull(db.subjektQueries.podleId(s).executeAsOne().cert_alias) // ne odkaz na chybějící soubor
    }

    @Test
    fun `obnovene cekajici trzby se poslou jako tataz trzba, ne nova`() {
        val dd = novaDbSDriverem()
        val p = Pokladna(dd.first, clock)
        val s = p.pridatSubjekt("Holičství", TestCerts.EIC, 24, "POKL1")
        val t = p.evidovat(s, 100, ZpusobPlatby.HOTOVE)
        val zaloha = ZalohaObsah(EetDatabase.Schema.version, clock.instant(), ZalohaDb(dd.first, dd.second).export(), emptyList())

        val (db, d) = novaDbSDriverem()
        ZalohaDb(db, d, clock).obnovit(zaloha)
        val obnovena = db.trzbaQueries.podleId(t.id).executeAsOne()
        assertEquals(t.identita(), obnovena.identita()) // stejné porad_cis, dat_trzby, částka…
        assertEquals(StavTrzby.CEKA, obnovena.stavTrzby)
        // Nová tržba na tomto zařízení dostane číslo z nové řady, ne „2“.
        assertTrue(Pokladna(db, clock).evidovat(s, 100, ZpusobPlatby.HOTOVE).porad_cis.startsWith("Z"))
    }

    @Test
    fun `obnova zalohy starsiho formatu bez novych sloupcu`() {
        // Záloha z verze 1: subjekt bez rada_porad_cis, DPH, karet a ukázky; tržba bez rozpisu DPH.
        val sloupceS = listOf("id", "nazev", "dic", "id_jednotky", "id_pokl", "cert_alias", "cert_platnost_do", "iban", "dalsi_porad_cis", "vytvoreno_ms")
        val sloupceT = listOf(
            "id", "subjekt_id", "eic_popl", "id_jednotky", "id_pokl", "porad_cis", "dat_trzby", "dat_trzby_ms", "den",
            "castka", "zpusob_platby", "stav", "pok", "pok_test", "pocet_pokusu", "posledni_chyba", "posledni_kod",
            "varovani", "pristi_pokus_ms", "storno_k", "vytvoreno_ms",
        )
        val zaloha = ZalohaObsah(
            1, clock.instant(),
            mapOf(
                "subjekt" to Tabulka(sloupceS, listOf(listOf("1", "Stará", "CZ1234567890", "5", "P", null, null, null, "2", "0"))),
                "trzba" to Tabulka(
                    sloupceT,
                    listOf(listOf("1", "1", "CZ1234567890", "5", "P", "1", "2027-02-01T10:15:30+01:00", "1801214130000", "2027-02-01",
                        "100", "HOTOVE", "ODESLANO", "987a6be5-6af5-44f3-b4fc-987654321000-02", "0", "1", null, null, null, "0", null, "0")),
                ),
            ),
            emptyList(),
        )
        val (db, d) = novaDbSDriverem()
        ZalohaDb(db, d, clock).obnovitVse(zaloha, Uloziste())
        val s = db.subjektQueries.vsechny().executeAsOne()
        assertEquals(true, s.bereKarty)
        assertEquals(false, s.jeUkazka)
        assertEquals(1, Pokladna(db).trzbyDne(LocalDate.of(2027, 2, 1)).size)
    }

    @Test
    fun `obnova s neodeslanymi trzbami navic nejde, po odeslani ano`() {
        val (zaloha, s, dd) = zalohaZTelefonu()
        val (db, d) = dd
        val p = Pokladna(db, clock)
        clock.posun(Duration.ofHours(1))
        val ceka = p.evidovat(s, 300, ZpusobPlatby.KARTA)
        val odmitnuta = p.evidovat(s, 400, ZpusobPlatby.HOTOVE)
        db.trzbaQueries.oznacitChybu("kód 6", 6, null, odmitnuta.id)
        val pred = stav(db)
        val u = Uloziste("cert-a")

        val e = assertFailsWith<ZalohaException> { ZalohaDb(db, d, clock).obnovitVse(zaloha, u) }
        assertContains(e.message!!, "neodeslané tržby (2)")
        assertEquals(pred, stav(db))
        assertEquals(setOf("cert-a"), u.aliasy())

        // Odmítnutá zůstává překážkou, dokud se neodešle.
        db.trzbaQueries.oznacitOdeslano("987a6be5-6af5-44f3-b4fc-987654321005-02", 0, null, ceka.id)
        assertFailsWith<ZalohaException> { ZalohaDb(db, d, clock).obnovit(zaloha) }
        p.znovuOdeslat(odmitnuta.id)
        db.vseOdeslano()
        ZalohaDb(db, d, clock).obnovitVse(zaloha, u)
        assertEquals(1, db.trzbaQueries.vsechny().executeAsList().size)
    }
}
