package cz.eet.data

import cz.eet.core.EetValidationException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PokladnaTest {
    private val clock = TestClock(Instant.parse("2027-02-01T09:15:30Z"))
    private val db = novaDb()
    private val pokladna = Pokladna(db, clock)
    private val holic = pokladna.pridatSubjekt("Holičství", "CZ1234567890", 24, "POKL1", "CZ6508000000192000145399")
    private val kadernice = pokladna.pridatSubjekt("Kadeřnictví", "CZ00000019", 34, "A")

    @Test
    fun `neplatny subjekt se neulozi`() {
        assertFailsWith<EetValidationException> { pokladna.pridatSubjekt("X", "CZ12", 1, "A") }
        assertFailsWith<EetValidationException> { pokladna.pridatSubjekt("X", "CZ1234567890", 0, "A") }
        assertFailsWith<EetValidationException> { pokladna.pridatSubjekt("X", "CZ1234567890", 1, "Pokladna č. 1") }
        assertEquals(2, pokladna.subjekty().size)
    }

    @Test
    fun `subjekt bez karet`() {
        val s = pokladna.pridatSubjekt("Trafika", "CZ1234567890", 3, "T")
        assertEquals(true, pokladna.subjekt(s)!!.bereKarty) // výchozí: bere karty
        pokladna.upravitSubjekt(s, "Trafika", "CZ1234567890", 3, "T", null, false, Dph.VYCHOZI_SAZBY, bereKarty = false)
        assertEquals(false, pokladna.subjekt(s)!!.bereKarty)
        val n = pokladna.pridatSubjekt("Stánek", "CZ1234567890", 4, "S", bereKarty = false)
        assertEquals(false, pokladna.subjekt(n)!!.bereKarty)
    }

    @Test
    fun `kazdy subjekt ma vlastni radu poradovych cisel`() {
        val a = pokladna.evidovat(holic, 25_000, ZpusobPlatby.HOTOVE)
        val b = pokladna.evidovat(holic, 30_000, ZpusobPlatby.KARTA)
        val c = pokladna.evidovat(kadernice, 10_000, ZpusobPlatby.QR)
        assertEquals(listOf("1", "2", "1"), listOf(a.porad_cis, b.porad_cis, c.porad_cis))
        assertEquals(3L, pokladna.subjekt(holic)!!.dalsi_porad_cis)
    }

    @Test
    fun `trzba si uklada kopii udaju subjektu`() {
        val t = pokladna.evidovat(holic, 25_000, ZpusobPlatby.HOTOVE)
        pokladna.upravitSubjekt(holic, "Holičství", "CZ1234567890", 44, "POKL2", null, false, Dph.VYCHOZI_SAZBY)
        val ulozena = pokladna.trzba(t.id)!!
        assertEquals(24L, ulozena.id_jednotky)
        assertEquals("POKL1", ulozena.id_pokl)
        assertEquals("CZ1234567890|24|POKL1|1|2027-02-01T10:15:30+01:00|250.00", ulozena.proEet().identita)
        assertEquals(StavTrzby.CEKA, ulozena.stavTrzby)
        assertEquals(0L, ulozena.pocet_pokusu)
    }

    @Test
    fun `den se pocita v prazskem case`() {
        clock.ted = Instant.parse("2027-01-31T23:30:00Z") // 1. 2. 0:30 SEČ
        val t = pokladna.evidovat(holic, 100, ZpusobPlatby.HOTOVE)
        assertEquals("2027-02-01", t.den)
        assertEquals("2027-02-01T00:30:00+01:00", t.dat_trzby)
    }

    @Test
    fun `castka musi byt kladna`() {
        assertFailsWith<EetValidationException> { pokladna.evidovat(holic, 0, ZpusobPlatby.HOTOVE) }
        assertFailsWith<EetValidationException> { pokladna.evidovat(holic, -100, ZpusobPlatby.HOTOVE) }
        assertFailsWith<EetValidationException> { pokladna.evidovat(999, 100, ZpusobPlatby.HOTOVE) }
    }

    @Test
    fun `storno je nova zaporna trzba a puvodni se nemeni`() {
        val t = pokladna.evidovat(holic, 25_000, ZpusobPlatby.KARTA)
        clock.posun(Duration.ofMinutes(5))
        val s = pokladna.stornovat(t.id)
        assertEquals(-25_000L, s.castka)
        assertEquals("KARTA", s.zpusob_platby)
        assertEquals(t.id, s.storno_k)
        assertEquals("2", s.porad_cis)
        assertEquals("2027-02-01T10:20:30+01:00", s.dat_trzby)
        assertEquals(t, pokladna.trzba(t.id))

        assertFailsWith<EetValidationException> { pokladna.stornovat(t.id) }
        assertFailsWith<EetValidationException> { pokladna.stornovat(s.id) }
    }

    @Test
    fun `denni soucty podle zpusobu platby vcetne storna`() {
        pokladna.evidovat(holic, 25_000, ZpusobPlatby.HOTOVE)
        val k = pokladna.evidovat(holic, 30_000, ZpusobPlatby.KARTA)
        pokladna.evidovat(holic, 10_000, ZpusobPlatby.QR)
        pokladna.stornovat(k.id)
        pokladna.evidovat(kadernice, 5_000, ZpusobPlatby.HOTOVE)
        clock.posun(Duration.ofDays(1))
        pokladna.evidovat(holic, 1_000, ZpusobPlatby.HOTOVE)

        val vse = pokladna.soucty(LocalDate.parse("2027-02-01"), LocalDate.parse("2027-02-28"))
        assertEquals(listOf("2027-02-02", "2027-02-01"), vse.map { it.den })
        val den1 = vse[1]
        assertEquals(30_000L, den1.hotove)
        assertEquals(0L, den1.karta)
        assertEquals(10_000L, den1.qr)
        assertEquals(40_000L, den1.celkem)
        assertEquals(5L, den1.pocet)

        val jenHolic = pokladna.soucty(LocalDate.parse("2027-02-01"), LocalDate.parse("2027-02-01"), holic).single()
        assertEquals(35_000L, jenHolic.celkem)

        assertEquals(5, pokladna.trzbyDne(LocalDate.parse("2027-02-01")).size)
        assertEquals(4, pokladna.trzbyDne(LocalDate.parse("2027-02-01"), holic).size)
        assertEquals(5, pokladna.zaObdobi(holic, LocalDate.parse("2027-02-01"), LocalDate.parse("2027-02-02")).size)
    }

    @Test
    fun `stav fronty a lhuty 24 a 48 hodin`() {
        assertEquals(StavFronty(0, null, varovat = false, lhutaPrekrocena = false), pokladna.stavFronty())
        val t = pokladna.evidovat(holic, 100, ZpusobPlatby.HOTOVE)
        clock.posun(Duration.ofHours(23))
        pokladna.evidovat(holic, 100, ZpusobPlatby.HOTOVE)
        var s = pokladna.stavFronty()
        assertEquals(2L, s.cekajicich)
        assertEquals(t.dat_trzby_ms, s.nejstarsiMs)
        assertFalse(s.varovat)

        clock.posun(Duration.ofHours(1))
        s = pokladna.stavFronty()
        assertTrue(s.varovat)
        assertFalse(s.lhutaPrekrocena)

        clock.posun(Duration.ofHours(24))
        assertTrue(pokladna.stavFronty().lhutaPrekrocena)
    }

    @Test
    fun `znovu odeslat jde jen u chyby`() {
        val t = pokladna.evidovat(holic, 100, ZpusobPlatby.HOTOVE)
        assertFalse(pokladna.znovuOdeslat(t.id))
        db.trzbaQueries.oznacitChybu("x", 4, null, t.id)
        assertTrue(pokladna.znovuOdeslat(t.id))
        assertEquals(StavTrzby.CEKA, pokladna.trzba(t.id)!!.stavTrzby)
        assertNull(pokladna.trzba(12345))
    }

    @Test
    fun `ukazkovy subjekt nic neposila a nepocita se do fronty ani souctu vsech`() {
        val u = pokladna.pridatUkazku()
        assertEquals(u, pokladna.pridatUkazku()) // druhý se nezaloží
        val s = pokladna.subjekt(u)!!
        assertTrue(s.jeUkazka)
        assertNull(s.cert_alias)
        assertFalse(pokladna.subjekt(holic)!!.jeUkazka)

        val t = pokladna.evidovat(u, 12_000, ZpusobPlatby.HOTOVE)
        assertEquals(StavTrzby.UKAZKA, t.stavTrzby)
        assertNull(t.pok)
        val st = pokladna.stornovat(t.id)
        assertEquals(StavTrzby.UKAZKA, st.stavTrzby)
        pokladna.evidovat(holic, 25_000, ZpusobPlatby.HOTOVE)

        assertEquals(1L, pokladna.stavFronty().cekajicich) // jen tržba holiče
        val den = Pokladna.den(clock.instant())
        assertEquals(1, pokladna.trzbyDne(den).size) // přehled všech subjektů ukázku nezahrne
        assertEquals(25_000L, pokladna.soucty(den, den).single().celkem)
        assertEquals(2, pokladna.trzbyDne(den, u).size) // po výběru ukázky ano
        assertEquals(0L, pokladna.soucty(den, den, u).single().celkem)

        assertFailsWith<EetValidationException> { pokladna.nastavitCertifikat(u, "alias", null) }
    }

    @Test
    fun `smazani subjektu i s trzbami`() {
        val t = pokladna.evidovat(kadernice, 10_000, ZpusobPlatby.QR)
        // Čekající tržba: smazat nejde, propadla by lhůta pro odeslání.
        val e = assertFailsWith<EetValidationException> { pokladna.smazatSubjekt(kadernice) }
        assertTrue("neodeslaných" in e.message!!)

        db.trzbaQueries.oznacitOdeslano(pok = "x", pokTest = 0, varovani = null, id = t.id)
        pokladna.nastavitCertifikat(kadernice, "cert-kadernice", null)
        pokladna.evidovat(holic, 5_000, ZpusobPlatby.HOTOVE)
        assertEquals("cert-kadernice", pokladna.smazatSubjekt(kadernice))
        assertNull(pokladna.subjekt(kadernice))
        assertNull(pokladna.trzba(t.id))
        assertEquals(listOf(holic), pokladna.subjekty().map { it.id })
        assertEquals(1L, pokladna.stavFronty().cekajicich) // tržba holiče zůstala

        // Ukázku jde smazat vždy.
        val u = pokladna.pridatUkazku()
        pokladna.evidovat(u, 1_000, ZpusobPlatby.HOTOVE)
        assertNull(pokladna.smazatSubjekt(u))
        assertNull(pokladna.subjekt(u))
    }

    @Test
    fun `QR - trzba dostane jen cislo ze zpravy pro prijemce`() {
        val ocekavane = pokladna.subjekt(holic)!!.dalsiPoradCis
        pokladna.evidovat(holic, 100, ZpusobPlatby.HOTOVE) // mezitím jiná tržba číslo spotřebovala
        val e = assertFailsWith<EetValidationException> { pokladna.evidovat(holic, 500, ZpusobPlatby.QR, ocekavanePoradCis = ocekavane) }
        assertTrue(e.message!!.contains("neuložila"))
        assertEquals("2", pokladna.subjekt(holic)!!.dalsiPoradCis) // číslo se nespotřebovalo
        val ok = pokladna.evidovat(holic, 500, ZpusobPlatby.QR, ocekavanePoradCis = "2")
        assertEquals("2", ok.porad_cis)
        // Druhé potvrzení téže QR platby (dvojí klepnutí) neuloží druhou tržbu.
        assertFailsWith<EetValidationException> { pokladna.evidovat(holic, 500, ZpusobPlatby.QR, ocekavanePoradCis = "2") }
        assertEquals(2, pokladna.trzbyDne(Pokladna.den(clock.instant()), holic).size)
    }

    @Test
    fun `zimni cas - dve trzby ve zdvojene hodine`() {
        clock.ted = Instant.parse("2027-10-31T00:30:00Z") // 02:30 letního času
        val a = pokladna.evidovat(holic, 100, ZpusobPlatby.HOTOVE)
        clock.ted = Instant.parse("2027-10-31T01:30:00Z") // 02:30 zimního času
        val b = pokladna.evidovat(holic, 200, ZpusobPlatby.HOTOVE)
        assertEquals("2027-10-31T02:30:00+02:00", a.dat_trzby)
        assertEquals("2027-10-31T02:30:00+01:00", b.dat_trzby)
        assertEquals(a.den, b.den)
        assertEquals(listOf(b.id, a.id), pokladna.trzbyDne(LocalDate.of(2027, 10, 31), holic).map { it.id })
        // Lhůty počítáme z okamžiku, ne z místního času: 23 h po první tržbě ještě nevaruje.
        clock.ted = Instant.parse("2027-10-31T23:30:00Z")
        assertFalse(pokladna.stavFronty().varovat)
        clock.ted = Instant.parse("2027-11-01T00:30:00Z")
        assertTrue(pokladna.stavFronty().varovat)
    }
}
