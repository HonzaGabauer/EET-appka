package cz.eet.data

import cz.eet.core.EetCertificateException
import cz.eet.core.EetCredentials
import cz.eet.core.EetEnvironment
import cz.eet.core.EetFormat
import cz.eet.core.EetMessageBuilder
import cz.eet.core.EetOdpoved
import cz.eet.core.EetResponseParser
import cz.eet.core.EetValidationException
import cz.eet.core.EetVysledek
import cz.eet.core.EetZprava
import cz.eet.data.db.EetDatabase
import cz.eet.data.db.Subjekt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import cz.eet.data.db.Trzba as DbTrzba

/**
 * Odesílání tržeb z fronty.
 *
 * - Tržba je v DB dřív, než začne síťové volání; síť nikdy neběží uvnitř transakce.
 * - Před pokusem se tržba „zamkne“ (posune se `pristi_pokus_ms`), takže ji souběžné volání
 *   (okamžité odeslání z UI a worker na pozadí) nepošle dvakrát.
 * - Kód -1, neplatná odpověď a síťová chyba → zůstává CEKA, další pokus s rostoucím odstupem.
 *   Ostatní chyby → CHYBA a ukázat uživateli.
 * - `prvni_zaslani` je true jen u úplně prvního pokusu; `uuid_zpravy` je při každém pokusu nové.
 * - Odpověď s jiným `uuid_zpravy`, než měla odeslaná zpráva, se nebere (pokus se zopakuje).
 * - Testovací potvrzení (`test="true"`, POK končí `-ff`) z produkce není platné → CHYBA.
 * - Tržba se nepodepíše certifikátem, který patří k jinému DIČ, než s jakým byla evidována.
 * - Odpověď, která dorazí, až když server tržbu přijal, se neztratí: tržba zůstane CEKA a při dalším
 *   pokusu se pošle se stejnými údaji (`prvni_zaslani="false"`) – EET ji podle identity tržby
 *   bere jako totéž, ne jako novou tržbu.
 *
 * Na Androidu ji spouští WorkManager ([zpracovat]) a tlačítko „Evidovat tržbu“ ([odeslat]).
 */
public class EetFronta(
    private val db: EetDatabase,
    private val transport: EetTransport,
    private val certifikaty: CertifikatProvider,
    private val clock: Clock = Clock.systemUTC(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Pokusí se tržbu odeslat hned (pokud čeká a je na řadě). Vrací její stav po pokusu. */
    public suspend fun odeslat(trzbaId: Long): DbTrzba? {
        val trzba = withContext(io) { db.trzbaQueries.podleId(trzbaId).executeAsOneOrNull() } ?: return null
        if (trzba.stavTrzby == StavTrzby.CEKA) pokus(trzba)
        return withContext(io) { db.trzbaQueries.podleId(trzbaId).executeAsOneOrNull() }
    }

    /** Projde čekající tržby, které jsou na řadě (nejstarší napřed). */
    public suspend fun zpracovat(limit: Int = 50): SouhrnFronty {
        val k = withContext(io) { db.trzbaQueries.kOdeslani(clock.millis(), limit.toLong()).executeAsList() }
        var odeslano = 0
        var opakovat = 0
        var chyba = 0
        var preskoceno = 0
        for (t in k) {
            when (pokus(t)) {
                StavTrzby.ODESLANO -> odeslano++
                StavTrzby.CEKA -> opakovat++
                StavTrzby.CHYBA -> chyba++
                StavTrzby.UKAZKA, null -> preskoceno++
            }
        }
        return SouhrnFronty(odeslano, opakovat, chyba, preskoceno)
    }

    /**
     * „Otestovat nastavení“: pošle ověřovací zprávu (`overeni="true"`, nic se neeviduje) s údaji
     * subjektu a jeho certifikátem. Úspěch = kód 0. Pořadové číslo se nespotřebuje.
     */
    public suspend fun overitNastaveni(subjekt: Subjekt): VysledekOvereni {
        val pripraveno = withContext(io) {
            try {
                val creds = certifikaty.certifikat(subjekt)
                val trzba = cz.eet.core.Trzba(
                    eicPopl = subjekt.dic,
                    idJednotky = subjekt.id_jednotky.toInt(),
                    idPokl = subjekt.id_pokl,
                    poradCis = "OVERENI",
                    datTrzby = EetFormat.dateTime(clock.instant()),
                    celkTrzbaHalere = 100,
                )
                Triple(creds, EetMessageBuilder.build(trzba, creds, prvniZaslani = true, overeni = true, datOdesl = clock.instant()), null)
            } catch (e: EetCertificateException) {
                Triple(null, null, "Certifikát: ${e.message}")
            } catch (e: EetValidationException) {
                Triple(null, null, e.message ?: "Neplatné nastavení subjektu")
            }
        }
        val (creds, zprava, chybaPripravy) = pripraveno
        if (creds == null || zprava == null) return VysledekOvereni(false, chybaPripravy!!, emptyList(), null)

        val nesoulad = creds.eic?.takeIf { it != subjekt.dic }
            ?.let { " Pozor: certifikát je vydaný pro $it, subjekt má DIČ ${subjekt.dic}." }.orEmpty()
        return when (val s = transport.odeslat(creds.environment, zprava)) {
            is EetSpojeni.Selhalo -> VysledekOvereni(false, "Spojení s EET selhalo: ${s.popis}", emptyList(), creds.environment)
            is EetSpojeni.Odpoved -> {
                val o = EetResponseParser.parse(s.telo)
                val (ok, popis) = when (o) {
                    is EetOdpoved.Chyba -> if (o.kod == 0) true to "Nastavení je v pořádku, EET zprávu přijala." else
                        false to (if (o.kod == -1) "EET je dočasně nedostupná (kód -1), zkuste to později." else popisChyby(o.kod, o.text))
                    is EetOdpoved.Potvrzeni -> true to "EET vrátila potvrzení."
                    is EetOdpoved.Neplatna -> false to "HTTP ${s.httpStatus}: ${o.duvod}"
                }
                VysledekOvereni(ok, popis + nesoulad, o.varovani, creds.environment)
            }
        }
    }

    /** Jeden pokus o odeslání. Vrací nový stav, nebo null, když tržbu mezitím zpracovává někdo jiný. */
    private suspend fun pokus(t: DbTrzba): StavTrzby? {
        val ted = clock.millis()
        val zamceno = withContext(io) {
            db.trzbaQueries.zamknout(zamekDo = ted + ZAMEK.toMillis(), id = t.id, ted = ted).value == 1L
        }
        if (!zamceno) return null
        val cisloPokusu = t.pocet_pokusu + 1

        val pripraveno: Pair<EetCredentials, EetZprava>? = withContext(io) {
            try {
                val subjekt = db.subjektQueries.podleId(t.subjekt_id).executeAsOne()
                val creds = certifikaty.certifikat(subjekt)
                // Tržba nese DIČ z doby evidence. Po změně DIČ subjektu by ji jinak podepsal certifikát
                // jiného poplatníka – EET by ji přijala jen s varováním 1. Takovou tržbu neposíláme.
                val eicCertifikatu = creds.eic
                if (eicCertifikatu != null && eicCertifikatu != t.eic_popl) {
                    zapsatChybu(
                        t,
                        "Certifikát subjektu patří k DIČ $eicCertifikatu, ale tržba je evidovaná pro DIČ ${t.eic_popl}. " +
                            "Odeslat ji jde jen certifikátem pro ${t.eic_popl}.",
                        null, null,
                    )
                    return@withContext null
                }
                creds to EetMessageBuilder.build(
                    t.proEet(), creds,
                    prvniZaslani = t.pocet_pokusu == 0L,
                    datOdesl = clock.instant(),
                )
            } catch (e: EetCertificateException) {
                zapsatChybu(t, "Certifikát: ${e.message}", null, null)
                null
            } catch (e: EetValidationException) {
                zapsatChybu(t, e.message ?: "Neplatná data tržby", null, null)
                null
            }
        }
        if (pripraveno == null) return withContext(io) { db.trzbaQueries.podleId(t.id).executeAsOneOrNull()?.stavTrzby }
        val (creds, zprava) = pripraveno
        val spojeni = transport.odeslat(creds.environment, zprava)

        return withContext(io) {
            when (spojeni) {
                is EetSpojeni.Selhalo -> opakovat(t, cisloPokusu, "Spojení s EET selhalo: ${spojeni.popis}", null)
                is EetSpojeni.Odpoved -> vyhodnotit(t, cisloPokusu, creds.environment, zprava, spojeni)
            }
        }
    }

    private fun vyhodnotit(t: DbTrzba, cisloPokusu: Long, prostredi: EetEnvironment, zprava: EetZprava, s: EetSpojeni.Odpoved): StavTrzby? {
        val odpoved = EetResponseParser.parse(s.telo)
        val varovani = odpoved.varovani.takeIf { it.isNotEmpty() }?.joinToString("\n") { "${it.kod}: ${it.text}" }
        // Odpověď musí patřit k odeslané zprávě (uuid_zpravy v hlavičce odpovědi). Když uuid chybí,
        // nejde to ověřit a odpověď se bere (u potvrzení ho specifikace vyžaduje, u chyby ne).
        val uuidOdpovedi = when (odpoved) {
            is EetOdpoved.Potvrzeni -> odpoved.uuidZpravy
            is EetOdpoved.Chyba -> odpoved.uuidZpravy
            is EetOdpoved.Neplatna -> null
        }
        if (uuidOdpovedi != null && !uuidOdpovedi.equals(zprava.uuidZpravy.toString(), ignoreCase = true)) {
            return opakovat(t, cisloPokusu, "Odpověď EET nepatří k odeslané zprávě (jiné uuid_zpravy), pošle se znovu.", null)
        }
        return when (odpoved) {
            is EetOdpoved.Potvrzeni -> {
                if (odpoved.test && prostredi == EetEnvironment.PRODUCTION) {
                    // Ostrá zpráva do produkce nikdy nedostane testovací POK; takové „potvrzení“ není platné.
                    zapsatChybu(
                        t,
                        "Produkční EET vrátila testovací potvrzení (POK ${odpoved.pok}). Tržba není zaevidovaná – odešlete ji znovu.",
                        null, varovani,
                    )
                } else if (zapsat(t) { db.trzbaQueries.oznacitOdeslano(odpoved.pok, if (odpoved.test) 1 else 0, varovani, t.id) }) {
                    StavTrzby.ODESLANO
                } else {
                    null
                }
            }
            is EetOdpoved.Chyba -> when (odpoved.vysledek) {
                EetVysledek.OPAKOVAT ->
                    opakovat(t, cisloPokusu, "EET dočasně nedostupná (kód -1): ${odpoved.text}", -1)
                EetVysledek.OVERENO ->
                    // Kód 0 patří jen k ověřovacímu režimu; u ostré tržby je to neočekávané.
                    zapsatChybu(t, "Neočekávaná odpověď EET (kód 0): ${odpoved.text}", 0, varovani)
                else -> zapsatChybu(t, popisChyby(odpoved.kod, odpoved.text), odpoved.kod.toLong(), varovani)
            }
            is EetOdpoved.Neplatna -> opakovat(t, cisloPokusu, "HTTP ${s.httpStatus}: ${odpoved.duvod}", null)
        }
    }

    private fun opakovat(t: DbTrzba, cisloPokusu: Long, chyba: String, kod: Long?): StavTrzby? =
        if (zapsat(t) { db.trzbaQueries.oznacitOpakovat(clock.millis() + odstup(cisloPokusu).toMillis(), chyba.take(500), kod, t.id) }) {
            StavTrzby.CEKA
        } else {
            null
        }

    private fun zapsatChybu(t: DbTrzba, chyba: String, kod: Long?, varovani: String?): StavTrzby? =
        if (zapsat(t) { db.trzbaQueries.oznacitChybu(chyba.take(500), kod, varovani, t.id) }) StavTrzby.CHYBA else null

    /**
     * Zapíše výsledek pokusu, jen když řádek [t] pořád nese tutéž tržbu. Během síťového volání mohla
     * proběhnout obnova zálohy a pod stejným id může být jiná tržba – té výsledek nepatří.
     */
    private fun zapsat(t: DbTrzba, zapis: () -> Unit): Boolean = db.transactionWithResult {
        val ted = db.trzbaQueries.podleId(t.id).executeAsOneOrNull()
        if (ted == null || !ted.jeTataTrzba(t)) {
            false
        } else {
            zapis()
            true
        }
    }

    public companion object {
        /** Jak dlouho je tržba zamčená pro jeden pokus (kdyby appka spadla uprostřed odeslání). */
        public val ZAMEK: Duration = Duration.ofMinutes(2)

        private val ODSTUPY = listOf(1L, 2L, 5L, 10L, 30L).map(Duration::ofMinutes)

        /** Odstup před dalším pokusem: 1, 2, 5, 10, 30 minut, pak každou hodinu. */
        public fun odstup(cisloPokusu: Long): Duration =
            ODSTUPY.getOrNull((cisloPokusu - 1).toInt().coerceAtLeast(0)) ?: Duration.ofHours(1)

        public fun popisChyby(kod: Int, text: String): String = when (kod) {
            2 -> "EET odmítla zprávu: neplatné kódování (kód 2)."
            3 -> "EET odmítla zprávu: nevyhovuje schématu (kód 3). $text"
            4 -> "EET odmítla podpis (kód 4). Certifikát je neplatný, propadlý, nebo je pro jiné prostředí."
            6 -> "EET odmítla DIČ poplatníka (kód 6). Zkontrolujte DIČ subjektu."
            7 -> "Datová zpráva je příliš velká (kód 7)."
            8 -> "EET zprávu nezpracovala kvůli technické chybě nebo chybě dat (kód 8)."
            else -> "EET odmítla zprávu (kód $kod): $text"
        }
    }
}
