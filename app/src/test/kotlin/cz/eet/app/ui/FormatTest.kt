package cz.eet.app.ui

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FormatTest {
    private val n = ' '

    @Test
    fun `castky v korunach`() {
        assertEquals("0,00${n}Kč", Format.kc(0))
        assertEquals("250,00${n}Kč", Format.kc(25_000))
        assertEquals("1${n}234,56${n}Kč", Format.kc(123_456))
        assertEquals("−250,00${n}Kč", Format.kc(-25_000))
        assertEquals("99${n}999${n}999,99${n}Kč", Format.kc(9_999_999_999))
    }

    @Test
    fun `cas a den v prazske zone`() {
        assertEquals("0:30", Format.cas(java.time.Instant.parse("2027-01-31T23:30:00Z").toEpochMilli()))
        val dnes = LocalDate.parse("2027-02-03")
        assertEquals("Dnes", Format.den(dnes, dnes))
        assertEquals("Včera", Format.den(dnes.minusDays(1), dnes))
        assertEquals("Pondělí 1. 2. 2027", Format.den(LocalDate.parse("2027-02-01"), dnes))
    }

    private fun vstup(klavesy: String) = klavesy.fold(CastkaVstup()) { v, c -> if (c == '<') v.smazat() else v.stisk(c) }

    @Test
    fun `zadavani castky`() {
        assertNull(vstup("").halere)
        assertEquals(25_000L, vstup("250").halere)
        assertEquals(25_050L, vstup("250,5").halere)
        assertEquals(25_055L, vstup("250,55").halere)
        assertEquals(25_055L, vstup("250,559").halere) // třetí desetinné místo se ignoruje
        assertEquals(50L, vstup(",5").halere)
        assertEquals("0,5", vstup(",5").text)
        assertEquals("5", vstup("005").text)
        assertEquals("1,5", vstup("1,,5").text)
        assertEquals("12345678", vstup("123456789").text) // max 8 číslic
        assertEquals("25", vstup("250<").text)
        assertEquals("", vstup("1<<").text)
        assertEquals("1${n}250,5", vstup("1250,5").zobrazeni)
        assertEquals("0", vstup("").zobrazeni)
    }

    @Test
    fun `kratky duvod cekani`() {
        assertEquals(
            "Bez připojení k internetu.",
            kratkyDuvod("Spojení s EET selhalo: Bez připojení k internetu (server EET nelze najít). (UnknownHostException: x)"),
        )
        assertEquals("EET je dočasně nedostupná.", kratkyDuvod("EET dočasně nedostupná (kód -1): text"))
        assertNull(kratkyDuvod(null))
    }

    @Test
    fun `cesky tvar poctu`() {
        assertEquals(listOf("1 tržba", "3 tržby", "5 tržeb", "0 tržeb"), listOf(1, 3, 5, 0).map { Format.pocet(it, "tržba", "tržby", "tržeb") })
    }
}
