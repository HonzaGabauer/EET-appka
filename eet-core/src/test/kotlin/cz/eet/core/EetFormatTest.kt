package cz.eet.core

import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EetFormatTest {

    @Test
    fun `zimni cas ma posun +01 00 a zadne milisekundy`() {
        assertEquals("2027-01-07T22:01:00+01:00", EetFormat.dateTime(Instant.parse("2027-01-07T21:01:00.789Z")))
    }

    @Test
    fun `letni cas ma posun +02 00`() {
        assertEquals("2027-07-01T11:02:18+02:00", EetFormat.dateTime(Instant.parse("2027-07-01T09:02:18Z")))
    }

    @Test
    fun `prechod na letni a zimni cas`() {
        // 28. 3. 2027 ve 2:00 SEČ se posouvá na 3:00 SELČ
        assertEquals("2027-03-28T01:59:59+01:00", EetFormat.dateTime(Instant.parse("2027-03-28T00:59:59Z")))
        assertEquals("2027-03-28T03:00:00+02:00", EetFormat.dateTime(Instant.parse("2027-03-28T01:00:00Z")))
        // 31. 10. 2027 ve 3:00 SELČ zpět na 2:00 SEČ – stejná místní hodina, jiný posun
        assertEquals("2027-10-31T02:30:00+02:00", EetFormat.dateTime(Instant.parse("2027-10-31T00:30:00Z")))
        assertEquals("2027-10-31T02:30:00+01:00", EetFormat.dateTime(Instant.parse("2027-10-31T01:30:00Z")))
    }

    @Test
    fun `datum vyhovuje vzoru z XSD`() {
        val s = EetFormat.dateTime(Instant.now())
        assertTrue(EetFormat.DATE_TIME_PATTERN.matches(s), s)
        assertFalse(s.endsWith("Z"))
    }

    @Test
    fun `castka ma presne dve desetinna mista`() {
        assertEquals("0.00", EetFormat.amount(0))
        assertEquals("0.05", EetFormat.amount(5))
        assertEquals("250.00", EetFormat.amount(25_000))
        assertEquals("1234.56", EetFormat.amount(123_456))
        assertEquals("-0.01", EetFormat.amount(-1))
        assertEquals("-250.00", EetFormat.amount(-25_000))
        assertEquals("99999999.99", EetFormat.amount(9_999_999_999))
        assertEquals("-99999999.99", EetFormat.amount(-9_999_999_999))
    }

    @Test
    fun `vsechny formatovane castky vyhovuji vzoru CastkaType`() {
        for (h in listOf(0L, 1, 9, 10, 99, 100, 101, 25_000, -1, -9, -10, -99, -100, -25_000, 9_999_999_999, -9_999_999_999)) {
            assertTrue(EetFormat.isValidAmount(EetFormat.amount(h)), "haléře $h → ${EetFormat.amount(h)}")
        }
        assertFalse(EetFormat.isValidAmount("-0.00"))
        assertFalse(EetFormat.isValidAmount("250"))
        assertFalse(EetFormat.isValidAmount("250.0"))
        assertFalse(EetFormat.isValidAmount("0250.00"))
    }

    @Test
    fun `castka mimo rozsah je chyba`() {
        assertFailsWith<EetValidationException> { EetFormat.amount(10_000_000_000) }
        assertFailsWith<EetValidationException> { EetFormat.amount(-10_000_000_000) }
    }

    @Test
    fun `prevod korun na halere`() {
        assertEquals(25_000L, EetFormat.halere(BigDecimal("250")))
        assertEquals(25_050L, EetFormat.halere(BigDecimal("250.5")))
        assertEquals(-1L, EetFormat.halere(BigDecimal("-0.01")))
        assertFailsWith<EetValidationException> { EetFormat.halere(BigDecimal("1.005")) }
    }

    @Test
    fun `povolene znaky`() {
        assertTrue(EetFormat.isAllowedText("Abc 123 /#-_.,:;\t\r\n~"))
        assertFalse(EetFormat.isAllowedText("Pokladna č. 1"))
        assertFalse(EetFormat.isAllowedText("\u0000"))
    }
}
