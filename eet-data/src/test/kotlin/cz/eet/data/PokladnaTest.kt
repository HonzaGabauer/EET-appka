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
}
