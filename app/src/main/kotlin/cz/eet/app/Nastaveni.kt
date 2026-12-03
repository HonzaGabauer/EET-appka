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
}
