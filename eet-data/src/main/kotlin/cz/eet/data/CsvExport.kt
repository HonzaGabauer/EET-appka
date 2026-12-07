package cz.eet.data

import cz.eet.data.db.Subjekt
import java.time.LocalDate
import cz.eet.data.db.Trzba as DbTrzba

/**
 * Export tržeb do CSV pro účetní. Formát pro český Excel: UTF-8 s BOM, oddělovač středník,
 * desetinná čárka, konec řádku CRLF. Částky v Kč se dvěma desetinnými místy.
 *
 * Má-li některá tržba rozpis DPH, přibudou za „Částka Kč“ sloupce „Základ X %“ a „DPH X %“
 * pro každou sazbu, která se v exportu vyskytuje (od nejvyšší).
 */
public object CsvExport {
    public val HLAVICKA: List<String> = listOf(
        "Pořadové číslo", "Datum a čas tržby", "Den", "Částka Kč", "Způsob platby", "Stav",
        "POK", "Testovací POK", "Storno k pořadovému číslu", "DIČ", "Evidenční jednotka", "Pokladna",
        "Počet pokusů", "Poslední chyba", "Varování",
    )

    /** Název souboru, např. `trzby_CZ1234567890_2027-02-01_2027-02-28.csv`. */
    public fun nazevSouboru(subjekt: Subjekt, od: LocalDate, do_: LocalDate): String =
        "trzby_${subjekt.dic}_${od}_$do_.csv"

    public fun csv(trzby: List<DbTrzba>): String {
        val poradCisPodleId = trzby.associate { it.id to it.porad_cis }
        val sazby = trzby.flatMap { t -> t.rozpisDph.map { it.sazba } }.distinct().sortedDescending()
        val sb = StringBuilder("﻿")
        radek(sb, HLAVICKA.take(4) + sazby.flatMap { listOf("Základ $it %", "DPH $it %") } + HLAVICKA.drop(4))
        trzby.forEach { t ->
            radek(
                sb,
                listOf(
                    t.porad_cis,
                    t.dat_trzby,
                    t.den,
                    kc(t.castka),
                ) + sazby.flatMap { sazba ->
                    val c = t.rozpisDph.firstOrNull { it.sazba == sazba }
                    if (c == null) listOf("", "") else listOf(kc(c.zaklad), kc(c.dan))
                } + listOf(
                    when (t.zpusob_platby) {
                        "HOTOVE" -> "hotově"
                        "KARTA" -> "karta"
                        "QR" -> "QR"
                        else -> t.zpusob_platby
                    },
                    when (t.stav) {
                        "ODESLANO" -> "odesláno"
                        "CEKA" -> "čeká"
                        "CHYBA" -> "chyba"
                        else -> t.stav
                    },
                    t.pok.orEmpty(),
                    if (t.pok_test == 1L) "ano" else "",
                    t.storno_k?.let { poradCisPodleId[it] ?: "#$it" }.orEmpty(),
                    t.eic_popl,
                    t.id_jednotky.toString(),
                    t.id_pokl,
                    t.pocet_pokusu.toString(),
                    t.posledni_chyba.orEmpty(),
                    t.varovani.orEmpty(),
                ),
            )
        }
        return sb.toString()
    }

    /** Haléře → „1234,50“ (bez oddělovače tisíců, aby to Excel bral jako číslo). */
    public fun kc(halere: Long): String {
        val abs = Math.abs(halere)
        return (if (halere < 0) "-" else "") + "${abs / 100},${(abs % 100).toString().padStart(2, '0')}"
    }

    private fun radek(sb: StringBuilder, pole: List<String>) {
        pole.joinTo(sb, ";") { pole1(it) }
        sb.append("\r\n")
    }

    private fun pole1(s: String): String =
        if (s.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
