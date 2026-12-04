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

    public fun pridatSubjekt(nazev: String, dic: String, idJednotky: Int, idPokl: String, iban: String? = null): Long {
        zkontrolovatSubjekt(dic, idJednotky, idPokl)
        return db.transactionWithResult {
            db.subjektQueries.vlozit(nazev, dic, idJednotky.toLong(), idPokl, null, null, iban?.let(Spayd::normalizovatIban), clock.millis())
            db.subjektQueries.posledniId().executeAsOne()
        }
    }

    public fun upravitSubjekt(id: Long, nazev: String, dic: String, idJednotky: Int, idPokl: String, iban: String?) {
        zkontrolovatSubjekt(dic, idJednotky, idPokl)
        db.subjektQueries.upravit(nazev, dic, idJednotky.toLong(), idPokl, iban?.let(Spayd::normalizovatIban), id)
    }

    public fun nastavitCertifikat(subjektId: Long, alias: String?, platnostDo: Instant?) {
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
     */
    public fun evidovat(subjektId: Long, castkaHalere: Long, zpusob: ZpusobPlatby): DbTrzba {
        if (castkaHalere <= 0) throw EetValidationException("Částka musí být větší než nula.")
        return vlozit(subjektId, castkaHalere, zpusob, stornoK = null)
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
        vlozit(puvodni.subjekt_id, -puvodni.castka, ZpusobPlatby.valueOf(puvodni.zpusob_platby), stornoK = trzbaId)
    }

    private fun vlozit(subjektId: Long, castka: Long, zpusob: ZpusobPlatby, stornoK: Long?): DbTrzba =
        db.transactionWithResult {
            val s = db.subjektQueries.podleId(subjektId).executeAsOneOrNull()
                ?: throw EetValidationException("Subjekt $subjektId neexistuje.")
            val ted = clock.instant()
            val datTrzby = EetFormat.dateTime(ted)
            val trzba = EetTrzba(
                eicPopl = s.dic,
                idJednotky = s.id_jednotky.toInt(),
                idPokl = s.id_pokl,
                poradCis = s.dalsi_porad_cis.toString(),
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
            )
            val id = db.trzbaQueries.posledniId().executeAsOne()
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
        return StavFronty(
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
