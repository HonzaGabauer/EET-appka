package cz.eet.app

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Vzhled(val popis: String) { SYSTEM("Podle systému"), SVETLY("Světlý"), TMAVY("Tmavý") }

/** Drobná nastavení appky (SharedPreferences). */
class Nastaveni(context: Context) {
    private val prefs = context.getSharedPreferences("nastaveni", Context.MODE_PRIVATE)

    private val _vzhled = MutableStateFlow(
        runCatching { Vzhled.valueOf(prefs.getString("vzhled", null) ?: "") }.getOrDefault(Vzhled.SYSTEM),
    )
    val vzhled: StateFlow<Vzhled> = _vzhled.asStateFlow()

    private val _subjekt = MutableStateFlow(prefs.getLong("subjekt", -1L).takeIf { it > 0 })
    /** Subjekt vybraný na hlavní obrazovce. */
    val vybranySubjekt: StateFlow<Long?> = _subjekt.asStateFlow()

    fun nastavitVzhled(v: Vzhled) {
        prefs.edit { putString("vzhled", v.name) }
        _vzhled.value = v
    }

    fun vybratSubjekt(id: Long?) {
        prefs.edit { putLong("subjekt", id ?: -1L) }
        _subjekt.value = id
    }

    /** O oprávnění k notifikacím (Android 13+) appka žádá jen jednou, pak jde zapnout v Nastavení. */
    var notifikaceVyzadany: Boolean
        get() = prefs.getBoolean("notifikaceVyzadany", false)
        set(v) = prefs.edit { putBoolean("notifikaceVyzadany", v) }

    /** Náhodné id této instalace – podle něj se na Drive drží historie záloh tohoto zařízení. */
    val idZarizeni: String
        get() = prefs.getString("idZarizeni", null) ?: java.util.UUID.randomUUID().toString().take(8)
            .also { prefs.edit { putString("idZarizeni", it) } }

    private val _denniZaloha = MutableStateFlow(prefs.getBoolean("denniZaloha", false))
    /** Denní automatická záloha na Google Drive. */
    val denniZaloha: StateFlow<Boolean> = _denniZaloha.asStateFlow()

    fun nastavitDenniZalohu(zapnuto: Boolean) {
        prefs.edit { putBoolean("denniZaloha", zapnuto) }
        _denniZaloha.value = zapnuto
    }

    /**
     * [posledniMs] = poslední úspěšná záloha na Drive. [chyba] = poslední pokus selhal, nebo – když
     * [neuplna] – záloha se nahrála, ale něco v ní chybí (certifikát).
     */
    data class StavZalohy(val posledniMs: Long?, val chyba: String?, val neuplna: Boolean = false)

    private val _stavZalohy = MutableStateFlow(
        StavZalohy(
            prefs.getLong("zalohaMs", -1L).takeIf { it > 0 },
            prefs.getString("zalohaChyba", null),
            prefs.getBoolean("zalohaNeuplna", false),
        ),
    )
    val stavZalohy: StateFlow<StavZalohy> = _stavZalohy.asStateFlow()

    /**
     * Úspěch ([cas]) zapíše čas zálohy a [chyba] je případné upozornění na neúplnou zálohu;
     * neúplnou zálohu nehlásíme jako bezvadnou. Neúspěch ([cas] null) si zapamatuje chybu.
     */
    fun zalohovano(cas: java.time.Instant?, chyba: String?) {
        val novy = StavZalohy(cas?.toEpochMilli() ?: _stavZalohy.value.posledniMs, chyba, neuplna = cas != null && chyba != null)
        prefs.edit {
            novy.posledniMs?.let { putLong("zalohaMs", it) }
            putString("zalohaChyba", novy.chyba)
            putBoolean("zalohaNeuplna", novy.neuplna)
        }
        _stavZalohy.value = novy
    }
}
