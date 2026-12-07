package cz.eet.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.eet.app.Vzhled

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val vzhled by vm.vzhled.collectAsStateWithLifecycle()
            val tmavy = when (vzhled) {
                Vzhled.SYSTEM -> isSystemInDarkTheme()
                Vzhled.SVETLY -> false
                Vzhled.TMAVY -> true
            }
            // Ikony systémových lišt podle zvoleného vzhledu (ne jen podle systému).
            DisposableEffect(tmavy) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { tmavy },
                    // Stejné závoje jako výchozí enableEdgeToEdge (Android 8 nemá tmavé ikony navigační lišty).
                    navigationBarStyle = SystemBarStyle.auto(0xE6FFFFFF.toInt(), 0x801B1B1B.toInt()) { tmavy },
                )
                onDispose {}
            }
            EetTheme(tmavy) { Aplikace(vm) }
        }
    }
}

private val Zelena = Color(0xFF1B6E4F)

@Composable
fun EetTheme(tmavy: Boolean, content: @Composable () -> Unit) {
    val barvy = if (tmavy) {
        darkColorScheme(primary = Color(0xFF7FD8AE), onPrimary = Color(0xFF003824), primaryContainer = Color(0xFF0F5238))
    } else {
        lightColorScheme(primary = Zelena, onPrimary = Color.White, primaryContainer = Color(0xFFA6F2CA))
    }
    MaterialTheme(colorScheme = barvy, content = content)
}

private enum class Zalozka(val popis: String) { POKLADNA("Pokladna"), TRZBY("Tržby"), NASTAVENI("Nastavení") }

@Composable
private fun Aplikace(vm: AppViewModel) {
    var zalozka by rememberSaveable { mutableStateOf(Zalozka.POKLADNA) }
    /** Otevřený editor subjektu: null = zavřený, 0 = nový, jinak id. */
    var editor by rememberSaveable { mutableStateOf<Long?>(null) }
    val fronta by vm.stavFronty.collectAsStateWithLifecycle()
    val hlaska by vm.hlaska.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(hlaska) {
        hlaska?.let {
            snackbar.showSnackbar(it)
            vm.hlaskaZobrazena()
        }
    }
    val zvm: ZalohaViewModel = viewModel()
    val hlaskaZalohy by zvm.hlaska.collectAsStateWithLifecycle()
    LaunchedEffect(hlaskaZalohy) {
        hlaskaZalohy?.let {
            snackbar.showSnackbar(it, withDismissAction = true, duration = SnackbarDuration.Long)
            zvm.hlaskaZobrazena()
        }
    }

    editor?.let { id ->
        BackHandler { editor = null }
        SubjektScreen(vm, if (id == 0L) null else id, zavrit = { editor = null })
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                Zalozka.entries.forEach { z ->
                    NavigationBarItem(
                        selected = zalozka == z,
                        onClick = { zalozka = z },
                        label = { Text(z.popis) },
                        icon = {
                            when (z) {
                                Zalozka.POKLADNA -> Icon(Icons.Filled.PointOfSale, null)
                                Zalozka.TRZBY -> BadgedBox(badge = {
                                    if (fronta.cekajicich > 0) Badge { Text(fronta.cekajicich.toString()) }
                                }) { Icon(Icons.AutoMirrored.Filled.ReceiptLong, null) }
                                Zalozka.NASTAVENI -> Icon(Icons.Filled.Settings, null)
                            }
                        },
                    )
                }
            }
        },
    ) { padding ->
        val m = Modifier.padding(padding)
        // Stav záložek (rozepsaná částka a rozpis DPH na pokladně…) přežije přepnutí na jinou záložku.
        val stavyZalozek = rememberSaveableStateHolder()
        stavyZalozek.SaveableStateProvider(zalozka.name) {
            when (zalozka) {
                Zalozka.POKLADNA -> PokladnaScreen(vm, m, otevritSubjekt = { editor = it ?: 0L })
                Zalozka.TRZBY -> TrzbyScreen(vm, m)
                Zalozka.NASTAVENI -> NastaveniScreen(vm, zvm, m, otevritSubjekt = { editor = it ?: 0L })
            }
        }
    }
}
