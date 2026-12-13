package cz.eet.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.eet.app.CertStore
import cz.eet.app.Vzhled
import cz.eet.app.graph
import cz.eet.core.EetCertificateException
import cz.eet.core.EetValidationException
import cz.eet.data.CastDph
import cz.eet.data.Dph
import cz.eet.data.Pokladna
import cz.eet.data.StavFronty
import cz.eet.data.StavTrzby
import cz.eet.data.VysledekOvereni
import cz.eet.data.ZpusobPlatby
import cz.eet.data.db.SouctyPoDnech
import cz.eet.data.db.Subjekt
import cz.eet.data.db.Trzba
import cz.eet.data.jeUkazka
import cz.eet.data.stavTrzby
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

/** Výsledek „Evidovat tržbu“ pro hlavní obrazovku. */
sealed class VysledekEvidence {
    abstract val castka: Long

    data class Odeslano(override val castka: Long, val pok: String, val test: Boolean, val poradCis: String) : VysledekEvidence()
    data class Ceka(override val castka: Long, val poradCis: String, val duvod: String?) : VysledekEvidence()
    /** Tržba je uložená, ale EET ji odmítla – musí ji vyřešit uživatel. */
    data class Chyba(override val castka: Long, val text: String, val poradCis: String) : VysledekEvidence()
    /** Tržba se vůbec neuložila (neplatná data, chyba databáze) – nic se neeviduje, částka zůstává. */
    data class Neulozeno(override val castka: Long, val text: String) : VysledekEvidence()
    data class Ukazka(override val castka: Long, val poradCis: String) : VysledekEvidence()
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    private val pokladna = g.pokladna

    val vzhled: StateFlow<Vzhled> = g.nastaveni.vzhled

    val subjekty: StateFlow<List<Subjekt>> =
        pokladna.subjektyFlow().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Vybraný subjekt na pokladně: uložený, nebo první. */
    val subjekt: StateFlow<Subjekt?> = combine(subjekty, g.nastaveni.vybranySubjekt) { seznam, id ->
        seznam.firstOrNull { it.id == id } ?: seznam.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Tik každou minutu: lhůty 24/48 h se mění s časem, i když se v databázi nic nezmění. */
    private val minuta = flow {
        while (true) {
            emit(Unit)
            delay(60_000)
        }
    }

    val stavFronty: StateFlow<StavFronty> = combine(pokladna.stavFrontyFlow(), minuta) { stav, _ -> stav }
        .map { withContext(Dispatchers.IO) { pokladna.stavFronty() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, StavFronty(0, null, false, false))

    fun vybratSubjekt(id: Long) = g.nastaveni.vybratSubjekt(id)
    fun nastavitVzhled(v: Vzhled) = g.nastaveni.nastavitVzhled(v)

    // --- pokladna --------------------------------------------------------------------------

    private val _vysledek = MutableStateFlow<VysledekEvidence?>(null)
    val vysledek: StateFlow<VysledekEvidence?> = _vysledek.asStateFlow()

    private val _odesilani = MutableStateFlow(false)
    val odesilani: StateFlow<Boolean> = _odesilani.asStateFlow()

    /** Sleduje poslední evidovanou tržbu, aby karta výsledku ukázala odeslání z fronty. */
    private var sledovani: Job? = null

    fun zavritVysledek() {
        sledovani?.cancel()
        _vysledek.value = null
    }

    private fun vysledekZ(t: Trzba): VysledekEvidence = when (t.stavTrzby) {
        StavTrzby.ODESLANO -> VysledekEvidence.Odeslano(t.castka, t.pok.orEmpty(), t.pok_test == 1L, t.porad_cis)
        StavTrzby.CEKA -> VysledekEvidence.Ceka(t.castka, t.porad_cis, t.posledni_chyba)
        StavTrzby.CHYBA -> VysledekEvidence.Chyba(t.castka, t.posledni_chyba ?: "Neznámá chyba", t.porad_cis)
        StavTrzby.UKAZKA -> VysledekEvidence.Ukazka(t.castka, t.porad_cis)
    }

    /**
     * Uloží tržbu a hned ji zkusí odeslat. [poUlozeni] se zavolá (na hlavním vlákně), až je tržba
     * bezpečně v databázi – teprve pak smí pokladna vymazat částku. Když se uložit nepodaří, částka
     * zůstane a ukáže se „Tržba se neuložila“; opakované stisknutí pak nevytvoří duplicitu.
     *
     * [subjektId] a [ocekavanePoradCis] (QR platba): tržba se uloží jen tomu subjektu a s tím
     * číslem, které zákazník viděl v QR kódu.
     */
    fun evidovat(
        castka: Long,
        zpusob: ZpusobPlatby,
        rozpisDph: List<CastDph> = emptyList(),
        subjektId: Long? = null,
        ocekavanePoradCis: String? = null,
        poUlozeni: () -> Unit = {},
    ) {
        val s = subjektId?.let(::subjektPodleId) ?: subjekt.value ?: return
        if (_odesilani.value) return
        _odesilani.value = true
        sledovani?.cancel()
        viewModelScope.launch {
            try {
                val t = try {
                    withContext(Dispatchers.IO) { pokladna.evidovat(s.id, castka, zpusob, rozpisDph, ocekavanePoradCis) }
                } catch (e: EetValidationException) {
                    _vysledek.value = VysledekEvidence.Neulozeno(castka, e.message ?: "Neplatná data")
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Chyba databáze (plné úložiště…): tržba není uložená, částka zůstává na pokladně.
                    _vysledek.value = VysledekEvidence.Neulozeno(castka, "Tržba se neuložila (${e.message ?: e.javaClass.simpleName}). Zkuste to znovu.")
                    return@launch
                }
                poUlozeni()
                // Odtud je tržba uložená a ve frontě: cokoli dalšího selže, odešle ji worker.
                _vysledek.value = vysledekZ(t)
                val po = try {
                    g.fronta.odeslat(t.id) ?: t
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    t
                }
                _vysledek.value = vysledekZ(po)
                if (po.stavTrzby == StavTrzby.CEKA) {
                    sledovani = viewModelScope.launch {
                        pokladna.trzbaFlow(t.id).filterNotNull().drop(1).collect { _vysledek.value = vysledekZ(it) }
                    }
                }
                runCatching { withContext(Dispatchers.IO) { g.planovac.naplanovat() } }
            } finally {
                _odesilani.value = false
            }
        }
    }

    // --- přehled tržeb ---------------------------------------------------------------------

    private val _den = MutableStateFlow(Pokladna.den(Instant.now()))
    val den: StateFlow<LocalDate> = _den.asStateFlow()

    /** Filtr subjektu v přehledu; null = všechny. */
    private val _filtr = MutableStateFlow<Long?>(null)
    val filtr: StateFlow<Long?> = _filtr.asStateFlow()

    /**
     * Filtr pro dotazy: „Vše“ ukázkové tržby nezahrnuje, takže když je subjekt jen jeden
     * (třeba jen ukázka), filtruje se rovnou na něj.
     */
    private val filtrDotazu = combine(_filtr, subjekty) { f, seznam -> f ?: seznam.singleOrNull()?.id }

    val trzbyDne: StateFlow<List<Trzba>> = combine(_den, filtrDotazu) { d, f -> d to f }
        .flatMapLatest { (d, f) -> pokladna.trzbyDneFlow(d, f) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val souctyDne: StateFlow<SouctyPoDnech?> = combine(_den, filtrDotazu) { d, f -> d to f }
        .flatMapLatest { (d, f) -> pokladna.souctyFlow(d, d, f).map { it.firstOrNull() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun posunoutDen(o: Long) { _den.value = _den.value.plusDays(o) }
    fun dnes() { _den.value = Pokladna.den(Instant.now()) }
    fun filtrovat(subjektId: Long?) { _filtr.value = subjektId }

    fun notifikacePovoleny(): Boolean = g.notifikace.povoleno()

    /** Zapamatuje si, že o oprávnění už žádal (vrací, jestli už žádal dřív). */
    fun notifikaceVyzadany(): Boolean = g.nastaveni.notifikaceVyzadany.also { g.nastaveni.notifikaceVyzadany = true }

    /** Přehled tržeb na daném dni pro všechny subjekty (z upozornění na odmítnutou tržbu). */
    fun zobrazitDen(d: LocalDate) {
        _den.value = minOf(d, Pokladna.den(Instant.now()))
        _filtr.value = null
    }

    private val _hlaska = MutableStateFlow<String?>(null)
    /** Krátká zpráva pro snackbar. */
    val hlaska: StateFlow<String?> = _hlaska.asStateFlow()
    fun hlaskaZobrazena() { _hlaska.value = null }

    fun stornovat(t: Trzba) {
        viewModelScope.launch {
            try {
                val s = withContext(Dispatchers.IO) { pokladna.stornovat(t.id) }
                val po = g.fronta.odeslat(s.id) ?: s
                _hlaska.value = "Storno ${Format.kc(s.castka)} – " + when (po.stavTrzby) {
                    StavTrzby.ODESLANO -> "odesláno"
                    StavTrzby.CEKA -> "čeká na odeslání"
                    StavTrzby.CHYBA -> "chyba: ${po.posledni_chyba}"
                    StavTrzby.UKAZKA -> "ukázka, neodesláno"
                }
                withContext(Dispatchers.IO) { g.planovac.naplanovat() }
            } catch (e: EetValidationException) {
                _hlaska.value = e.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _hlaska.value = "Storno se neuložilo: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun znovuOdeslat(t: Trzba) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { pokladna.znovuOdeslat(t.id) }
            val po = g.fronta.odeslat(t.id)
            _hlaska.value = when (po?.stavTrzby) {
                StavTrzby.ODESLANO -> "Tržba ${t.porad_cis} odeslána"
                StavTrzby.CEKA -> "Tržba ${t.porad_cis} čeká na odeslání"
                else -> "Chyba: ${po?.posledni_chyba}"
            }
            withContext(Dispatchers.IO) { g.planovac.naplanovat() }
        }
    }

    fun odeslatFrontuTed() {
        viewModelScope.launch {
            val s = g.fronta.zpracovat()
            _hlaska.value = "Odesláno ${s.odeslano}, čeká ${s.opakovat}, chyba ${s.chyba}"
            withContext(Dispatchers.IO) { g.planovac.naplanovat() }
        }
    }

    // --- subjekty a certifikáty ------------------------------------------------------------

    fun infoCertifikatu(alias: String?): CertStore.Info? = alias?.let { g.certifikaty.info(it) }

    /** Uloží subjekt; vrací chybovou hlášku, nebo null při úspěchu. */
    suspend fun ulozitSubjekt(
        id: Long?,
        nazev: String,
        dic: String,
        jednotka: String,
        pokladnaId: String,
        iban: String,
        platceDph: Boolean,
        sazbyDph: String,
        bereKarty: Boolean,
    ): Pair<Long?, String?> =
        withContext(Dispatchers.IO) {
            val j = jednotka.trim().toIntOrNull() ?: return@withContext null to "Číslo evidenční jednotky musí být číslo."
            if (nazev.isBlank()) return@withContext null to "Vyplňte název."
            try {
                val d = dic.trim().uppercase().let { if (it.startsWith("CZ")) it else "CZ$it" }
                val ib = iban.replace(" ", "").uppercase().ifBlank { null }
                val sazby = Dph.sazby(sazbyDph)
                if (id == null) {
                    val nove = pokladna.pridatSubjekt(nazev.trim(), d, j, pokladnaId.trim(), ib, platceDph, sazby, bereKarty)
                    // První skutečný subjekt nahradí na pokladně ukázku.
                    if (subjekt.value?.jeUkazka != false) g.nastaveni.vybratSubjekt(nove)
                    nove to null
                } else {
                    pokladna.upravitSubjekt(id, nazev.trim(), d, j, pokladnaId.trim(), ib, platceDph, sazby, bereKarty)
                    id to null
                }
            } catch (e: EetValidationException) {
                null to e.message
            }
        }

    /** Načte .p12 ze souboru, ověří heslo a přiřadí certifikát subjektu. */
    suspend fun nahratCertifikat(subjektId: Long, uri: Uri, heslo: String): Result<CertStore.Info> =
        withContext(Dispatchers.IO) {
            try {
                val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext Result.failure(IllegalStateException("Soubor nejde otevřít."))
                if (bytes.size > 100_000) return@withContext Result.failure(IllegalStateException("Soubor je příliš velký, nejde o certifikát .p12."))
                val info = g.certifikaty.importovat(bytes, heslo.toCharArray())
                val stary = pokladna.subjekt(subjektId)?.cert_alias
                pokladna.nastavitCertifikat(subjektId, info.alias, info.platnostDo)
                stary?.let { g.certifikaty.smazat(it) }
                Result.success(info)
            } catch (e: EetCertificateException) {
                Result.failure(e)
            } catch (e: java.io.IOException) {
                Result.failure(e)
            }
        }

    suspend fun overit(subjektId: Long): VysledekOvereni? {
        val s = withContext(Dispatchers.IO) { pokladna.subjekt(subjektId) } ?: return null
        return g.fronta.overitNastaveni(s)
    }

    /** Založí (nebo najde) ukázkový subjekt a vybere ho na pokladně. */
    fun zalozitUkazku() {
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) { pokladna.pridatUkazku() }
            g.nastaveni.vybratSubjekt(id)
        }
    }

    /** Smaže subjekt i s tržbami a certifikátem; vrací chybovou hlášku, nebo null při úspěchu. */
    suspend fun smazatSubjekt(id: Long): String? = withContext(Dispatchers.IO) {
        try {
            pokladna.smazatSubjekt(id)?.let { g.certifikaty.smazat(it) }
            if (_filtr.value == id) _filtr.value = null
            g.planovac.naplanovat()
            null
        } catch (e: EetValidationException) {
            e.message
        }
    }

    fun subjektPodleId(id: Long): Subjekt? = subjekty.value.firstOrNull { it.id == id }

    companion object {
        /** Zbývající dny platnosti certifikátu. */
        fun dnuDoKonce(platnostDoMs: Long?): Long? = platnostDoMs?.let {
            java.time.Duration.between(Instant.now(), Instant.ofEpochMilli(it)).toDays()
        }
    }
}
