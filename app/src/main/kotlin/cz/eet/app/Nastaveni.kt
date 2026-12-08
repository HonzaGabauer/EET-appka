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

    private val _denniZaloha = MutableStateFlow(prefs.getBoolean("denniZaloha", false))
    /** Denní automatická záloha na Google Drive. */
    val denniZaloha: StateFlow<Boolean> = _denniZaloha.asStateFlow()

    fun nastavitDenniZalohu(zapnuto: Boolean) {
        prefs.edit { putBoolean("denniZaloha", zapnuto) }
        _denniZaloha.value = zapnuto
    }

    data class StavZalohy(val posledniMs: Long?, val chyba: String?)

    private val _stavZalohy = MutableStateFlow(
        StavZalohy(prefs.getLong("zalohaMs", -1L).takeIf { it > 0 }, prefs.getString("zalohaChyba", null)),
    )
    val stavZalohy: StateFlow<StavZalohy> = _stavZalohy.asStateFlow()

    /** Úspěch ([cas]) smaže poslední chybu; neúspěch ([cas] null) si chybu zapamatuje. */
    fun zalohovano(cas: java.time.Instant?, chyba: String?) {
        val novy = StavZalohy(cas?.toEpochMilli() ?: _stavZalohy.value.posledniMs, if (cas != null) null else chyba)
        prefs.edit {
            novy.posledniMs?.let { putLong("zalohaMs", it) }
            putString("zalohaChyba", novy.chyba)
        }
        _stavZalohy.value = novy
    }
}
