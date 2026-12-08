package cz.eet.data

import cz.eet.core.EetValidationException
import cz.eet.data.db.Subjekt
import cz.eet.data.db.Trzba as DbTrzba

/**
 * Část tržby v jedné sazbě DPH. [sazba] v procentech, [castka] v haléřích **včetně DPH**
 * (u storna záporná). Do EET se DPH neposílá (EET 2.0 zná jen celkovou částku); rozpis slouží
 * pro export účetní a účtenky.
 */
public data class CastDph(val sazba: Int, val castka: Long) {
    /** Daň z ceny včetně daně: castka × sazba / (100 + sazba), zaokrouhleno na haléře. */
    val dan: Long get() = Dph.zaokrouhlit(castka * sazba, 100L + sazba)

    /** Základ daně = cena včetně daně − daň. */
    val zaklad: Long get() = castka - dan
}

/** Součet za jednu sazbu: cena včetně DPH, základ a daň (v haléřích). */
public data class SouhrnSazby(val sazba: Int, val castka: Long, val zaklad: Long, val dan: Long)

public object Dph {
    /** Sazby nového subjektu (první je výchozí). Sazby se mění zákonem – jdou upravit u subjektu. */
    public val VYCHOZI_SAZBY: List<Int> = listOf(21, 12)

    /** „21, 12“ → [21, 12]. Celá procenta 0–99, bez opakování, aspoň jedna. */
    public fun sazby(text: String): List<Int> {
        val casti = text.split(',', ';', ' ').map { it.trim().removeSuffix("%").trim() }.filter { it.isNotEmpty() }
        val sazby = casti.map { c ->
            c.toIntOrNull()?.takeIf { it in 0..99 }
                ?: throw EetValidationException("Neplatná sazba DPH „$c“ – zadejte celá procenta, např. 21, 12.")
        }
        if (sazby.isEmpty()) throw EetValidationException("Zadejte aspoň jednu sazbu DPH, např. 21, 12.")
        if (sazby.toSet().size != sazby.size) throw EetValidationException("Sazby DPH se opakují.")
        return sazby
    }

    public fun sazbyText(sazby: List<Int>): String = sazby.joinToString(", ")

    /** Uložený rozpis „21=12000;12=34000“ → části; null/prázdné = bez rozpisu. */
    public fun rozpis(text: String?): List<CastDph> =
        text.orEmpty().split(';').filter { it.isNotBlank() }.map { p ->
            val (s, c) = p.split('=')
            CastDph(s.toInt(), c.toLong())
        }

    public fun rozpisText(casti: List<CastDph>): String? =
        casti.takeIf { it.isNotEmpty() }?.joinToString(";") { "${it.sazba}=${it.castka}" }

    /** Sečte části se stejnou sazbou a vynechá nulové; pořadí podle prvního výskytu sazby. */
    public fun sloucit(casti: List<CastDph>): List<CastDph> =
        casti.groupBy { it.sazba }.map { (s, c) -> CastDph(s, c.sumOf { it.castka }) }.filter { it.castka != 0L }

    /**
     * Souhrn DPH za tržby (např. za den), sazby od nejvyšší. Daň a základ se sčítají po tržbách
     * (každá tržba = doklad zaokrouhlený zvlášť), takže souhrn sedí se součtem řádků exportu.
     * Storna se odečtou; tržby bez rozpisu (neplátce) se nezapočtou. Sazba s nulovou částkou se vynechá.
     */
    public fun souhrn(trzby: List<DbTrzba>): List<SouhrnSazby> =
        trzby.flatMap { it.rozpisDph }.groupBy { it.sazba }
            .map { (s, c) -> SouhrnSazby(s, c.sumOf { it.castka }, c.sumOf { it.zaklad }, c.sumOf { it.dan }) }
            .filter { it.castka != 0L || it.dan != 0L }
            .sortedByDescending { it.sazba }

    /** a / b zaokrouhlené na celé, polovina od nuly (b > 0). */
    internal fun zaokrouhlit(a: Long, b: Long): Long {
        val q = (Math.abs(a) * 2 + b) / (2 * b)
        return if (a < 0) -q else q
    }
}

public val Subjekt.platceDph: Boolean get() = platce_dph == 1L

/** Sazby subjektu (první je výchozí). */
public val Subjekt.sazbyDph: List<Int>
    get() = sazby_dph?.let { runCatching { Dph.sazby(it) }.getOrNull() } ?: Dph.VYCHOZI_SAZBY

/** Rozpis tržby podle sazeb DPH; prázdný u neplátce (a u tržeb z doby, kdy nebyl plátcem). */
public val DbTrzba.rozpisDph: List<CastDph> get() = Dph.rozpis(rozpis_dph)
