package cz.eet.core

/**
 * Údaje evidované tržby (XML element `<Data>`).
 *
 * Při opakovaném odeslání musí zůstat **všechny** hodnoty stejné (hlavně [datTrzby] jako hotový
 * řetězec) – jinak by šlo o novou tržbu. Proto se datum ukládá už naformátované přes
 * [EetFormat.dateTime].
 *
 * Částky jsou v haléřích (`25000` = `250.00` Kč).
 */
public data class Trzba(
    val eicPopl: String,
    val idJednotky: Int,
    val idPokl: String,
    val poradCis: String,
    val datTrzby: String,
    val celkTrzbaHalere: Long,
    val eicPoverujiciho: String? = null,
    val povereniVicePopl: Boolean? = null,
    val urcenoCerpZuctHalere: Long? = null,
    val cerpZuctHalere: Long? = null,
) {
    /**
     * Identita tržby podle kap. 4 spec: stejné hodnoty = totéž zaslání, ne duplicita.
     * `eic_popl|id_jednotky|id_pokl|porad_cis|dat_trzby|celk_trzba`
     */
    val identita: String
        get() = listOf(eicPopl, idJednotky.toString(), idPokl, poradCis, datTrzby, EetFormat.amount(celkTrzbaHalere))
            .joinToString("|")

    /** Zkontroluje hodnoty proti pravidlům XSD. Vyhodí [EetValidationException] s českou zprávou. */
    public fun validate() {
        require(EetFormat.EIC.matches(eicPopl)) { "Neplatné DIČ poplatníka „$eicPopl“ (očekáváno CZ a 8–10 číslic)." }
        eicPoverujiciho?.let {
            require(EetFormat.EIC.matches(it)) { "Neplatné DIČ pověřujícího poplatníka „$it“." }
        }
        require(idJednotky in 1..999_999_999) { "Neplatné číslo evidenční jednotky $idJednotky (1–999999999)." }
        require(EetFormat.STRING20.matches(idPokl)) {
            "Neplatné označení pokladny „$idPokl“ (1–20 znaků: písmena bez diakritiky, číslice, . , : ; / # - _ mezera)."
        }
        require(EetFormat.STRING25.matches(poradCis)) {
            "Neplatné pořadové číslo „$poradCis“ (1–25 znaků: písmena bez diakritiky, číslice, . , : ; / # - _ mezera)."
        }
        require(EetFormat.DATE_TIME_PATTERN.matches(datTrzby)) { "Neplatný formát data tržby „$datTrzby“." }
        EetFormat.amount(celkTrzbaHalere)
        urcenoCerpZuctHalere?.let { EetFormat.amount(it) }
        cerpZuctHalere?.let { EetFormat.amount(it) }
    }

    private inline fun require(ok: Boolean, message: () -> String) {
        if (!ok) throw EetValidationException(message())
    }
}
