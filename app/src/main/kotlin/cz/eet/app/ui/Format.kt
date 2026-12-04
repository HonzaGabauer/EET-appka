package cz.eet.app.ui

import cz.eet.core.EetFormat
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Formátování pro zobrazení (čistý Kotlin, bez Androidu). */
object Format {
    private const val NBSP = ' '
    private val CAS = DateTimeFormatter.ofPattern("H:mm")
    private val DATUM = DateTimeFormatter.ofPattern("d. M. yyyy")
    private val DNY = listOf("pondělí", "úterý", "středa", "čtvrtek", "pátek", "sobota", "neděle")

    /** 123456 → „1 234,56 Kč“ (nezlomitelné mezery), záporné s „−“. */
    fun kc(halere: Long): String = cislo(halere) + NBSP + "Kč"

    fun cislo(halere: Long): String {
        val abs = Math.abs(halere)
        val cele = (abs / 100).toString().reversed().chunked(3).joinToString(NBSP.toString()).reversed()
        val sign = if (halere < 0) "−" else ""
        return sign + cele + "," + (abs % 100).toString().padStart(2, '0')
    }

    fun cas(epochMs: Long): String = CAS.format(Instant.ofEpochMilli(epochMs).atZone(EetFormat.PRAGUE))

    fun datum(den: LocalDate): String = DATUM.format(den)

    /** Český tvar podle počtu: pocet(1, "subjekt", "subjekty", "subjektů") = „1 subjekt“. */
    fun pocet(n: Int, jeden: String, dvaAzCtyri: String, vic: String): String =
        "$n " + when (n) { 1 -> jeden; in 2..4 -> dvaAzCtyri; else -> vic }

    fun den(den: LocalDate, dnes: LocalDate): String = when (den) {
        dnes -> "Dnes"
        dnes.minusDays(1) -> "Včera"
        else -> DNY[den.dayOfWeek.value - 1].replaceFirstChar { it.uppercase() } + " " + datum(den)
    }

    fun datumCas(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(EetFormat.PRAGUE).let { DATUM.format(it) + " " + CAS.format(it) }
}

/**
 * Zadávání částky na klávesnici pokladny: číslice, desetinná čárka (max. 2 místa), mazání.
 * Nejvýš 8 číslic před čárkou (limit EET je 99 999 999,99 Kč).
 */
data class CastkaVstup(val text: String = "") {
    fun stisk(znak: Char): CastkaVstup {
        val carka = text.indexOf(',')
        return when {
            znak == ',' -> when {
                carka >= 0 -> this
                text.isEmpty() -> CastkaVstup("0,")
                else -> CastkaVstup("$text,")
            }
            znak.isDigit() -> when {
                carka >= 0 && text.length - carka > 2 -> this
                carka < 0 && text == "0" -> CastkaVstup(znak.toString())
                carka < 0 && text.length >= 8 -> this
                else -> CastkaVstup(text + znak)
            }
            else -> this
        }
    }

    fun smazat(): CastkaVstup = CastkaVstup(text.dropLast(1))

    /** Částka v haléřích, nebo null pro prázdný vstup. */
    val halere: Long?
        get() {
            if (text.isEmpty()) return null
            val (cele, des) = text.split(',').let { it[0] to it.getOrElse(1) { "" } }
            return (cele.ifEmpty { "0" }.toLong() * 100) + des.padEnd(2, '0').toLong()
        }

    /** Pro displej: „0“, „1 250“, „12,5“. */
    val zobrazeni: String
        get() {
            if (text.isEmpty()) return "0"
            val carka = text.indexOf(',')
            val cele = if (carka >= 0) text.substring(0, carka) else text
            val skup = cele.reversed().chunked(3).joinToString(" ").reversed()
            return if (carka >= 0) skup + text.substring(carka) else skup
        }
}
