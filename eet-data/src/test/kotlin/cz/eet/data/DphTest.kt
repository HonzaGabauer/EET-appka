package cz.eet.data

import cz.eet.core.EetValidationException
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DphTest {
    @Test
    fun `dan z ceny vcetne dane se zaokrouhli na halere`() {
        assertEquals(CastDph(21, 12_100).dan, 2_100)   // 121 Kč → 21 Kč DPH, základ 100 Kč
        assertEquals(CastDph(21, 12_100).zaklad, 10_000)
        assertEquals(CastDph(12, 34_000).dan, 3_643)   // 340 × 12/112 = 36,428… → 36,43
        assertEquals(CastDph(12, 34_000).zaklad, 30_357)
        assertEquals(CastDph(0, 5_000).dan, 0)
        // Storno je zrcadlové (zaokrouhlení symetricky od nuly).
        assertEquals(CastDph(12, -34_000).dan, -3_643)
        // Polovina se zaokrouhlí od nuly: 1 haléř × 100/200 = 0,5 → 1.
        assertEquals(1, Dph.zaokrouhlit(100, 200))
        assertEquals(-1, Dph.zaokrouhlit(-100, 200))
    }

    @Test
    fun `sazby z textu`() {
        assertEquals(listOf(21, 12), Dph.sazby("21, 12"))
        assertEquals(listOf(12, 21, 0), Dph.sazby("12 % ; 21%,0"))
        assertFailsWith<EetValidationException> { Dph.sazby("") }
        assertFailsWith<EetValidationException> { Dph.sazby("21, 21") }
        assertFailsWith<EetValidationException> { Dph.sazby("21, 10.5") }
        assertFailsWith<EetValidationException> { Dph.sazby("120") }
    }

    @Test
    fun `neplatce rozpis neuklada`() {
        val p = Pokladna(novaDb())
        val s = p.pridatSubjekt("Kadeřnictví", "CZ1234567890", 1, "A")
        val t = p.evidovat(s, 50_000, ZpusobPlatby.HOTOVE, listOf(CastDph(21, 50_000)))
        assertNull(t.rozpis_dph)
        assertEquals(emptyList(), t.rozpisDph)
    }

    @Test
    fun `platce - vychozi sazba, rozpis a storno`() {
        val p = Pokladna(novaDb())
        val hospoda = p.pridatSubjekt("Hospoda", "CZ1234567890", 1, "BAR", platceDph = true, sazbyDph = listOf(12, 21))

        // Bez rozpisu: celá částka ve výchozí (první) sazbě.
        val a = p.evidovat(hospoda, 15_000, ZpusobPlatby.HOTOVE)
        assertEquals(listOf(CastDph(12, 15_000)), a.rozpisDph)

        // Jídlo 340 Kč (12 %) + pivo 2 × 60 Kč (21 %); stejné sazby se sečtou.
        val b = p.evidovat(
            hospoda, 46_000, ZpusobPlatby.KARTA,
            listOf(CastDph(12, 34_000), CastDph(21, 6_000), CastDph(21, 6_000)),
        )
        assertEquals(listOf(CastDph(12, 34_000), CastDph(21, 12_000)), b.rozpisDph)
        assertEquals(46_000, b.castka) // do EET jde jen celková částka

        assertFailsWith<EetValidationException> {
            p.evidovat(hospoda, 46_000, ZpusobPlatby.KARTA, listOf(CastDph(12, 34_000)))
        }

        // Storno nese zrcadlový rozpis, i když se mezitím změnily sazby subjektu.
        p.upravitSubjekt(hospoda, "Hospoda", "CZ1234567890", 1, "BAR", null, true, listOf(21))
        val storno = p.stornovat(b.id)
        assertEquals(listOf(CastDph(12, -34_000), CastDph(21, -12_000)), storno.rozpisDph)
        assertEquals(listOf(CastDph(21, 10_000)), p.evidovat(hospoda, 10_000, ZpusobPlatby.HOTOVE).rozpisDph)
    }

    @Test
    fun `denni souhrn DPH po sazbach vcetne storna`() {
        val clock = TestClock(java.time.Instant.parse("2027-02-01T11:00:00Z"))
        val p = Pokladna(novaDb(), clock)
        val hospoda = p.pridatSubjekt("Hospoda", "CZ1234567890", 1, "BAR", platceDph = true, sazbyDph = listOf(12, 21))
        p.evidovat(hospoda, 46_000, ZpusobPlatby.KARTA, listOf(CastDph(12, 34_000), CastDph(21, 12_000)))
        p.evidovat(hospoda, 34_000, ZpusobPlatby.HOTOVE) // výchozí 12 %
        val storno = p.evidovat(hospoda, 12_100, ZpusobPlatby.HOTOVE, listOf(CastDph(21, 12_100)))
        p.stornovat(storno.id)
        val neplatce = p.pridatSubjekt("Kadeřnictví", "CZ00000019", 2, "A")
        p.evidovat(neplatce, 50_000, ZpusobPlatby.HOTOVE)

        val souhrn = Dph.souhrn(p.trzbyDne(LocalDate.of(2027, 2, 1)))
        // Storno 121 Kč se odečte, neplátce se nezapočte; sazby od nejvyšší.
        assertEquals(
            listOf(SouhrnSazby(21, 12_000, 9_917, 2_083), SouhrnSazby(12, 68_000, 60_714, 7_286)),
            souhrn,
        )
        // Daň po dokladech se může lišit od daně ze součtu: 3 × 1 Kč při 21 % = 3 × 0,17, ne 0,52.
        val s2 = p.pridatSubjekt("Stánek", "CZ1234567890", 3, "S", platceDph = true, sazbyDph = listOf(21))
        repeat(3) { p.evidovat(s2, 100, ZpusobPlatby.HOTOVE) }
        assertEquals(listOf(SouhrnSazby(21, 300, 249, 51)), Dph.souhrn(p.trzbyDne(LocalDate.of(2027, 2, 1), s2)))
        assertEquals(emptyList(), Dph.souhrn(p.trzbyDne(LocalDate.of(2027, 2, 1), neplatce)))
    }

    @Test
    fun `CSV ma sloupce zakladu a DPH po sazbach`() {
        val clock = TestClock(java.time.Instant.parse("2027-02-01T11:00:00Z"))
        val p = Pokladna(novaDb(), clock)
        val s = p.pridatSubjekt("Hospoda", "CZ1234567890", 1, "BAR", platceDph = true)
        p.evidovat(s, 46_000, ZpusobPlatby.KARTA, listOf(CastDph(12, 34_000), CastDph(21, 12_000)))
        p.evidovat(s, 12_100, ZpusobPlatby.HOTOVE)
        val radky = CsvExport.csv(p.zaObdobi(s, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 1)))
            .removePrefix("﻿").split("\r\n")
        val hlavicka = radky[0].split(";")
        assertEquals(
            listOf("Pořadové číslo", "Datum a čas tržby", "Den", "Částka Kč", "Základ 21 %", "DPH 21 %", "Základ 12 %", "DPH 12 %", "Způsob platby"),
            hlavicka.take(9),
        )
        assertEquals(listOf("460,00", "99,17", "20,83", "303,57", "36,43", "karta"), radky[1].split(";").subList(3, 9))
        assertEquals(listOf("121,00", "100,00", "21,00", "", "", "hotově"), radky[2].split(";").subList(3, 9))
        // Neplátce: bez sloupců DPH.
        val n = p.pridatSubjekt("Kadeřnictví", "CZ00000019", 2, "A")
        p.evidovat(n, 100, ZpusobPlatby.HOTOVE)
        val bez = CsvExport.csv(p.zaObdobi(n, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 1)))
        assertTrue(bez.removePrefix("﻿").startsWith(CsvExport.HLAVICKA.joinToString(";")))
    }
}
