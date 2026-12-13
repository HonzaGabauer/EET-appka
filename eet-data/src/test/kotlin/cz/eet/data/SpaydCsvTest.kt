package cz.eet.data

import cz.eet.core.EetValidationException
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SpaydCsvTest {
    @Test
    fun `SPAYD retezec`() {
        assertEquals(
            "SPD*1.0*ACC:CZ6508000000192000145399*AM:250.50*CC:CZK*MSG:Trzba 15 Holicstvi*X-VS:15",
            Spayd.platba("CZ65 0800 0000 1920 0014 5399", 25_050, "Tržba 15 Holičství*", "15"),
        )
        // Nečíselné pořadové číslo se jako VS nepoužije.
        assertEquals(
            "SPD*1.0*ACC:CZ6508000000192000145399*AM:1.00*CC:CZK*MSG:A-7",
            Spayd.platba("CZ6508000000192000145399", 100, "A-7", "A-7"),
        )
    }

    @Test
    fun `IBAN se kontroluje`() {
        assertEquals("CZ6508000000192000145399", Spayd.normalizovatIban("cz65 0800 0000 1920 0014 5399"))
        assertFailsWith<EetValidationException> { Spayd.normalizovatIban("CZ6608000000192000145399") }
        assertFailsWith<EetValidationException> { Spayd.normalizovatIban("CZ65080000001920001453") }
        assertFailsWith<EetValidationException> { Spayd.normalizovatIban("123") }
        assertFailsWith<EetValidationException> { Spayd.platba("CZ6508000000192000145399", 0, "x") }
    }

    @Test
    fun `IBAN z cisla uctu`() {
        assertEquals("CZ6508000000192000145399", Spayd.ibanZCislaUctu("19-2000145399/0800"))
        assertEquals("CZ6508000000192000145399", Spayd.normalizovatIban("19 - 2000145399 / 0800"))
        // Příklad z ČNB.
        assertEquals("CZ6907101781240000004159", Spayd.normalizovatIban("178124-4159/0710"))
        assertEquals("CZ6907101781240000004159", Spayd.normalizovatIban(Spayd.ibanZCislaUctu("178124-4159/0710")))
        // Výsledek vždy projde kontrolou IBANu.
        Spayd.normalizovatIban(Spayd.ibanZCislaUctu("2000145399/0800"))
        assertFailsWith<EetValidationException> { Spayd.normalizovatIban("19-2000145398/0800") } // modulo 11
        assertFailsWith<EetValidationException> { Spayd.normalizovatIban("2000145399/080") }
        assertFailsWith<EetValidationException> { Spayd.normalizovatIban("abc/0800") }
    }

    @Test
    fun `cislo uctu z IBAN`() {
        assertEquals("19-2000145399/0800", Spayd.cisloUctu("CZ65 0800 0000 1920 0014 5399"))
        assertEquals("2000145399/0800", Spayd.cisloUctu(Spayd.ibanZCislaUctu("2000145399/0800")))
        assertEquals(null, Spayd.cisloUctu("SK3112000000198742637541"))
    }

    @Test
    fun `subjekt s cislem uctu ulozi IBAN`() {
        val p = Pokladna(novaDb())
        val id = p.pridatSubjekt("X", "CZ1234567890", 1, "A", "19-2000145399/0800")
        assertEquals("CZ6508000000192000145399", p.subjekt(id)!!.iban)
    }

    @Test
    fun `subjekt s chybnym IBAN se neulozi`() {
        val p = Pokladna(novaDb())
        assertFailsWith<EetValidationException> { p.pridatSubjekt("X", "CZ1234567890", 1, "A", "CZ6608000000192000145399") }
        val id = p.pridatSubjekt("X", "CZ1234567890", 1, "A", "cz65 0800 0000 1920 0014 5399")
        assertEquals("CZ6508000000192000145399", p.subjekt(id)!!.iban)
    }

    @Test
    fun `CSV export`() {
        val clock = TestClock(Instant.parse("2027-02-01T09:15:30Z"))
        val p = Pokladna(novaDb(), clock)
        val s = p.pridatSubjekt("Holičství; \"U Nováků\"", "CZ1234567890", 24, "POKL1")
        val a = p.evidovat(s, 25_050, ZpusobPlatby.HOTOVE)
        p.evidovat(s, 9_900, ZpusobPlatby.KARTA)
        p.stornovat(a.id)
        val den = LocalDate.of(2027, 2, 1)
        val csv = CsvExport.csv(p.zaObdobi(s, den, den))
        assertTrue(csv.startsWith("﻿Pořadové číslo;Datum a čas tržby;"))
        val radky = csv.removePrefix("﻿").split("\r\n").filter { it.isNotEmpty() }
        assertEquals(4, radky.size)
        assertEquals("1;2027-02-01T10:15:30+01:00;2027-02-01;250,50;hotově;čeká;;;;CZ1234567890;24;POKL1;0;;", radky[1])
        assertTrue(radky[3].startsWith("3;2027-02-01T10:15:30+01:00;2027-02-01;-250,50;hotově;čeká;;;1;"))
        assertEquals("trzby_CZ1234567890_2027-02-01_2027-02-01.csv", CsvExport.nazevSouboru(p.subjekt(s)!!, den, den))
        assertEquals("-0,05", CsvExport.kc(-5))
        assertEquals("1234,00", CsvExport.kc(123_400))
    }
}
