package cz.eet.data

import cz.eet.core.EetFormat
import cz.eet.core.EetValidationException
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import app.cash.sqldelight.coroutines.mapToOneOrNull
import cz.eet.data.db.EetDatabase
import cz.eet.data.db.SouctyPoDnech
import cz.eet.data.db.Subjekt
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import cz.eet.core.Trzba as EetTrzba
import cz.eet.data.db.Trzba as DbTrzba

/**
 * Práce s tržbami a subjekty v lokální databázi. Nic neposílá – odeslání dělá [EetFronta].
 * Volání jsou blokující (SQLite); z UI je volejte mimo hlavní vlákno.
 */
public class Pokladna(
    private val db: EetDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    // --- subjekty --------------------------------------------------------------------------

    public fun pridatSubjekt(
        nazev: String,
        dic: String,
        idJednotky: Int,
        idPokl: String,
        iban: String? = null,
        platceDph: Boolean = false,
        sazbyDph: List<Int> = Dph.VYCHOZI_SAZBY,
        bereKarty: Boolean = true,
    ): Long {
        zkontrolovatSubjekt(dic, idJednotky, idPokl)
        val sazby = Dph.sazby(Dph.sazbyText(sazbyDph))
        return db.transactionWithResult {
            db.subjektQueries.vlozit(nazev, dic, idJednotky.toLong(), idPokl, null, null, iban?.let(Spayd::normalizovatIban), clock.millis())
            val id = db.subjektQueries.posledniId().executeAsOne()
            db.subjektQueries.nastavitDph(if (platceDph) 1 else 0, Dph.sazbyText(sazby), id)
            db.subjektQueries.nastavitKarty(if (bereKarty) 1 else 0, id)
            id
        }
    }

    public fun upravitSubjekt(
        id: Long,
        nazev: String,
        dic: String,
        idJednotky: Int,
        idPokl: String,
        iban: String?,
        platceDph: Boolean,
        sazbyDph: List<Int>,
        bereKarty: Boolean = true,
    ) {
        zkontrolovatSubjekt(dic, idJednotky, idPokl)
        val sazby = Dph.sazby(Dph.sazbyText(sazbyDph))
        db.transaction {
            db.subjektQueries.upravit(nazev, dic, idJednotky.toLong(), idPokl, iban?.let(Spayd::normalizovatIban), id)
            db.subjektQueries.nastavitDph(if (platceDph) 1 else 0, Dph.sazbyText(sazby), id)
            db.subjektQueries.nastavitKarty(if (bereKarty) 1 else 0, id)
        }
    }

    /**
     * Založí ukázkový subjekt (smyšlené DIČ, bez certifikátu). Jeho tržby dostanou stav UKAZKA
     * a nikam se neposílají. Když už ukázkový subjekt existuje, vrátí ten.
     */
    public fun pridatUkazku(): Long = db.transactionWithResult {
        db.subjektQueries.ukazkovy().executeAsOneOrNull()?.id ?: run {
            db.subjektQueries.vlozit("Ukázka", UKAZKA_DIC, 1, "UKAZKA", null, null, null, clock.millis())
            val id = db.subjektQueries.posledniId().executeAsOne()
            db.subjektQueries.nastavitUkazku(id)
            id
        }
    }

    /**
     * Smaže subjekt i s jeho tržbami. Nejde, dokud má tržby bez POK (čekající nebo odmítnuté) –
     * ty je potřeba nejdřív odeslat. U ukázkového subjektu to neplatí.
     * Vrací alias certifikátu, který má platforma smazat z úložiště (nebo null).
     */
    public fun smazatSubjekt(id: Long): String? = db.transactionWithResult {
        val s = db.subjektQueries.podleId(id).executeAsOneOrNull()
            ?: throw EetValidationException("Subjekt $id neexistuje.")
        if (!s.jeUkazka) {
            val nevyrizene = db.trzbaQueries.nevyrizeneSubjektu(id).executeAsOne()
            if (nevyrizene > 0) {
                throw EetValidationException(
                    "Subjekt má $nevyrizene neodeslaných tržeb. Nejdřív je odešlete, pak ho půjde smazat.",
                )
            }
        }
        db.trzbaQueries.smazatSubjektu(id)
        db.subjektQueries.smazat(id)
        s.cert_alias
    }

    public fun nastavitCertifikat(subjektId: Long, alias: String?, platnostDo: Instant?) {
        if (alias != null && subjekt(subjektId)?.jeUkazka == true) {
            throw EetValidationException("Ukázkový subjekt certifikát mít nemůže – založte nový subjekt.")
        }
        db.subjektQueries.nastavitCertifikat(alias, platnostDo?.toEpochMilli(), subjektId)
    }

    public fun subjekty(): List<Subjekt> = db.subjektQueries.vsechny().executeAsList()

    public fun subjekt(id: Long): Subjekt? = db.subjektQueries.podleId(id).executeAsOneOrNull()

    private fun zkontrolovatSubjekt(dic: String, idJednotky: Int, idPokl: String) {
        // Stejná pravidla jako u datové zprávy – chybu chceme ukázat hned při nastavení.
        EetTrzba(dic, idJednotky, idPokl, "1", EetFormat.dateTime(Instant.EPOCH), 0).validate()
    }

    // --- tržby -----------------------------------------------------------------------------

    /**
     * Uloží novou tržbu do fronty (stav CEKA) a přidělí jí další pořadové číslo subjektu.
     * Datum tržby = teď. Odeslání: [EetFronta.odeslat].
     *
     * U plátce DPH se uloží rozpis podle sazeb: [rozpisDph] (součet musí dát částku), nebo – když
     * je prázdný – celá částka ve výchozí sazbě subjektu. U neplátce se rozpis ignoruje.
     *
     * [ocekavanePoradCis]: číslo, které uživatel viděl (QR platba – je ve zprávě pro příjemce). Když
     * by tržba dostala jiné, nic se neuloží a vyhodí se [EetValidationException].
     */
    public fun evidovat(
        subjektId: Long,
        castkaHalere: Long,
        zpusob: ZpusobPlatby,
        rozpisDph: List<CastDph> = emptyList(),
        ocekavanePoradCis: String? = null,
    ): DbTrzba {
        if (castkaHalere <= 0) throw EetValidationException("Částka musí být větší než nula.")
        return vlozit(subjektId, castkaHalere, zpusob, stornoK = null, rozpis = rozpisDph, ocekavanePoradCis = ocekavanePoradCis)
    }

    /**
     * Storno = nová tržba se zápornou částkou, původní se nemění. Každou tržbu lze stornovat jen
     * jednou a storno samo stornovat nejde.
     */
    public fun stornovat(trzbaId: Long): DbTrzba = db.transactionWithResult {
        val puvodni = db.trzbaQueries.podleId(trzbaId).executeAsOneOrNull()
            ?: throw EetValidationException("Tržba $trzbaId neexistuje.")
        if (puvodni.storno_k != null || puvodni.castka < 0) throw EetValidationException("Storno nejde stornovat.")
        if (db.trzbaQueries.stornoK(trzbaId).executeAsList().isNotEmpty()) {
            throw EetValidationException("Tržba ${puvodni.porad_cis} už je stornovaná.")
        }
        // Storno nese zrcadlový rozpis DPH původní tržby (i kdyby se mezitím změnily sazby subjektu).
        val rozpis = puvodni.rozpisDph.map { it.copy(castka = -it.castka) }
        vlozit(puvodni.subjekt_id, -puvodni.castka, ZpusobPlatby.valueOf(puvodni.zpusob_platby), stornoK = trzbaId, rozpis = rozpis, storno = true)
    }

    private fun vlozit(
        subjektId: Long,
        castka: Long,
        zpusob: ZpusobPlatby,
        stornoK: Long?,
        rozpis: List<CastDph>,
        storno: Boolean = false,
        ocekavanePoradCis: String? = null,
    ): DbTrzba =
        db.transactionWithResult {
            val s = db.subjektQueries.podleId(subjektId).executeAsOneOrNull()
                ?: throw EetValidationException("Subjekt $subjektId neexistuje.")
            if (ocekavanePoradCis != null && ocekavanePoradCis != s.dalsiPoradCis) {
                throw EetValidationException(
                    "Pořadové číslo se mezitím změnilo ($ocekavanePoradCis → ${s.dalsiPoradCis}). Tržba se neuložila – " +
                        "ukažte zákazníkovi nový QR kód.",
                )
            }
            val rozpisDph = when {
                storno -> rozpis
                !s.platceDph -> emptyList()
                rozpis.isEmpty() -> listOf(CastDph(s.sazbyDph.first(), castka))
                else -> Dph.sloucit(rozpis).also { r ->
                    if (r.sumOf { it.castka } != castka) throw EetValidationException("Rozpis DPH nedává celkovou částku.")
                    if (r.any { it.castka <= 0 || it.sazba !in 0..99 }) throw EetValidationException("Neplatný rozpis DPH.")
                }
            }
            val ted = clock.instant()
            val datTrzby = EetFormat.dateTime(ted)
            val trzba = EetTrzba(
                eicPopl = s.dic,
                idJednotky = s.id_jednotky.toInt(),
                idPokl = s.id_pokl,
                poradCis = s.dalsiPoradCis,
                datTrzby = datTrzby,
                celkTrzbaHalere = castka,
            )
            trzba.validate()
            db.subjektQueries.posunoutPoradCis(subjektId)
            db.trzbaQueries.vlozit(
                subjekt_id = subjektId,
                eic_popl = trzba.eicPopl,
                id_jednotky = trzba.idJednotky.toLong(),
                id_pokl = trzba.idPokl,
                porad_cis = trzba.poradCis,
                dat_trzby = datTrzby,
                dat_trzby_ms = ted.toEpochMilli(),
                den = den(ted).toString(),
                castka = castka,
                zpusob_platby = zpusob.name,
                pristi_pokus_ms = ted.toEpochMilli(),
                storno_k = stornoK,
                vytvoreno_ms = ted.toEpochMilli(),
                rozpis_dph = Dph.rozpisText(rozpisDph),
            )
            val id = db.trzbaQueries.posledniId().executeAsOne()
            if (s.jeUkazka) db.trzbaQueries.oznacitUkazku(id)
            db.trzbaQueries.podleId(id).executeAsOne()
        }

    public fun trzba(id: Long): DbTrzba? = db.trzbaQueries.podleId(id).executeAsOneOrNull()

    /** Tržba sledovaná v čase (např. karta výsledku, než ji fronta odešle). */
    public fun trzbaFlow(id: Long): Flow<DbTrzba?> = db.trzbaQueries.podleId(id).asFlow().mapToOneOrNull(io)

    /** Tržby jednoho dne, nejnovější napřed. [subjektId] null = všechny subjekty. */
    public fun trzbyDne(den: LocalDate, subjektId: Long? = null): List<DbTrzba> =
        db.trzbaQueries.dne(den.toString(), subjektId).executeAsList()

    /** Denní součty (hotově / karta / QR / celkem, včetně storen), nejnovější den napřed. */
    public fun soucty(od: LocalDate, do_: LocalDate, subjektId: Long? = null): List<SouctyPoDnech> =
        db.trzbaQueries.souctyPoDnech(od.toString(), do_.toString(), subjektId).executeAsList()

    /** Tržby subjektu za období (pro export), nejstarší napřed. */
    public fun zaObdobi(subjektId: Long, od: LocalDate, do_: LocalDate): List<DbTrzba> =
        db.trzbaQueries.zaObdobi(subjektId, od.toString(), do_.toString()).executeAsList()

    /** „Odeslat znovu“ u tržby ve stavu CHYBA (po opravě certifikátu nebo nastavení). */
    public fun znovuOdeslat(trzbaId: Long): Boolean =
        db.trzbaQueries.znovuOdeslat(clock.millis(), trzbaId).value == 1L

    public fun stavFronty(): StavFronty {
        val pocet = db.trzbaQueries.pocetCekajicich().executeAsOne()
        val n = db.trzbaQueries.nejstarsiCekajici().executeAsOne()
        return stav(pocet, n.nejstarsi, n.pristiPokus)
    }

    private fun stav(pocet: Long, nejstarsi: Long?, pristiPokus: Long?): StavFronty {
        val ceka = nejstarsi?.let { Duration.ofMillis(clock.millis() - it) }
        val odmitnute = db.trzbaQueries.odmitnute().executeAsOne()
        return StavFronty(
            odmitnutych = odmitnute.pocet,
            odmitnutaOd = odmitnute.nejstarsiDen?.let { LocalDate.parse(it) },
            cekajicich = pocet,
            nejstarsiMs = nejstarsi,
            varovat = ceka != null && ceka >= VAROVANI_PO,
            lhutaPrekrocena = ceka != null && ceka >= LHUTA,
            pristiPokusMs = pristiPokus,
        )
    }

    // --- reaktivní dotazy pro UI (znovu se vyhodnotí při každé změně tabulek) ---------------

    public fun subjektyFlow(): Flow<List<Subjekt>> = db.subjektQueries.vsechny().asFlow().mapToList(io)

    public fun trzbyDneFlow(den: LocalDate, subjektId: Long? = null): Flow<List<DbTrzba>> =
        db.trzbaQueries.dne(den.toString(), subjektId).asFlow().mapToList(io)

    public fun souctyFlow(od: LocalDate, do_: LocalDate, subjektId: Long? = null): Flow<List<SouctyPoDnech>> =
        db.trzbaQueries.souctyPoDnech(od.toString(), do_.toString(), subjektId).asFlow().mapToList(io)

    /** Stav fronty; přepočítá se při změně tržeb (lhůty 24/48 h se ale samy s časem nepřepočtou). */
    public fun stavFrontyFlow(): Flow<StavFronty> =
        db.trzbaQueries.nejstarsiCekajici().asFlow().mapToOne(io).map { n ->
            stav(db.trzbaQueries.pocetCekajicich().executeAsOne(), n.nejstarsi, n.pristiPokus)
        }

    public companion object {
        /** Po této době čekání appka varuje. */
        public val VAROVANI_PO: Duration = Duration.ofHours(24)

        /** Zákonná lhůta pro dodatečné odeslání po výpadku. */
        public val LHUTA: Duration = Duration.ofHours(48)

        /** Smyšlené DIČ ukázkového subjektu. */
        public const val UKAZKA_DIC: String = "CZ1234567890"

        public fun den(okamzik: Instant): LocalDate = okamzik.atZone(EetFormat.PRAGUE).toLocalDate()
    }
}

/** Údaje datové zprávy z uložené tržby – při každém pokusu stejné. */
public fun DbTrzba.proEet(): EetTrzba = EetTrzba(
    eicPopl = eic_popl,
    idJednotky = id_jednotky.toInt(),
    idPokl = id_pokl,
    poradCis = porad_cis,
    datTrzby = dat_trzby,
    celkTrzbaHalere = castka,
)

public val DbTrzba.stavTrzby: StavTrzby get() = StavTrzby.valueOf(stav)

/** Identita tržby podle specifikace (eic_popl|id_jednotky|id_pokl|porad_cis|dat_trzby|celk_trzba). */
public fun DbTrzba.identita(): String = listOf(eic_popl, id_jednotky, id_pokl, porad_cis, dat_trzby, castka).joinToString("|")

/** Tentýž záznam tržby (stejné id i identita) – např. po obnově zálohy pod stejným id. */
public fun DbTrzba.jeTataTrzba(jina: DbTrzba): Boolean =
    id == jina.id && subjekt_id == jina.subjekt_id && identita() == jina.identita()
