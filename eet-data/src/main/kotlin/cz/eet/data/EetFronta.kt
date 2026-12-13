package cz.eet.data

import cz.eet.core.EetCertificateException
import cz.eet.core.EetFormat
import cz.eet.core.EetMessageBuilder
import cz.eet.core.EetOdpoved
import cz.eet.core.EetResponseParser
import cz.eet.core.EetValidationException
import cz.eet.core.EetVysledek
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

        val pripraveno = withContext(io) {
            try {
                val subjekt = db.subjektQueries.podleId(t.subjekt_id).executeAsOne()
                val creds = certifikaty.certifikat(subjekt)
                val zprava = EetMessageBuilder.build(
                    t.proEet(), creds,
                    prvniZaslani = t.pocet_pokusu == 0L,
                    datOdesl = clock.instant(),
                )
                creds.environment to zprava
            } catch (e: EetCertificateException) {
                chyba(t.id, "Certifikát: ${e.message}", null, null)
                null
            } catch (e: EetValidationException) {
                chyba(t.id, e.message ?: "Neplatná data tržby", null, null)
                null
            }
        } ?: return StavTrzby.CHYBA

        val (prostredi, zprava) = pripraveno
        val spojeni = transport.odeslat(prostredi, zprava)

        return withContext(io) {
            when (spojeni) {
                is EetSpojeni.Selhalo -> opakovat(t.id, cisloPokusu, "Spojení s EET selhalo: ${spojeni.popis}", null)
                is EetSpojeni.Odpoved -> vyhodnotit(t.id, cisloPokusu, spojeni)
            }
        }
    }

    private fun vyhodnotit(id: Long, cisloPokusu: Long, s: EetSpojeni.Odpoved): StavTrzby {
        val odpoved = EetResponseParser.parse(s.telo)
        val varovani = odpoved.varovani.takeIf { it.isNotEmpty() }?.joinToString("\n") { "${it.kod}: ${it.text}" }
        return when (odpoved) {
            is EetOdpoved.Potvrzeni -> {
                db.trzbaQueries.oznacitOdeslano(odpoved.pok, if (odpoved.test) 1 else 0, varovani, id)
                StavTrzby.ODESLANO
            }
            is EetOdpoved.Chyba -> when (odpoved.vysledek) {
                EetVysledek.OPAKOVAT ->
                    opakovat(id, cisloPokusu, "EET dočasně nedostupná (kód -1): ${odpoved.text}", -1)
                EetVysledek.OVERENO ->
                    // Kód 0 patří jen k ověřovacímu režimu; u ostré tržby je to neočekávané.
                    chyba(id, "Neočekávaná odpověď EET (kód 0): ${odpoved.text}", 0, varovani)
                else -> chyba(id, popisChyby(odpoved.kod, odpoved.text), odpoved.kod.toLong(), varovani)
            }
            is EetOdpoved.Neplatna -> opakovat(id, cisloPokusu, "HTTP ${s.httpStatus}: ${odpoved.duvod}", null)
        }
    }

    private fun opakovat(id: Long, cisloPokusu: Long, chyba: String, kod: Long?): StavTrzby {
        db.trzbaQueries.oznacitOpakovat(clock.millis() + odstup(cisloPokusu).toMillis(), chyba.take(500), kod, id)
        return StavTrzby.CEKA
    }

    private fun chyba(id: Long, chyba: String, kod: Long?, varovani: String?): StavTrzby {
        db.trzbaQueries.oznacitChybu(chyba.take(500), kod, varovani, id)
        return StavTrzby.CHYBA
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
