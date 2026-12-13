package cz.eet.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Store
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.eet.app.BuildConfigInfo
import cz.eet.app.Vzhled
import cz.eet.data.jeUkazka

@Composable
fun NastaveniScreen(vm: AppViewModel, zvm: ZalohaViewModel, modifier: Modifier, otevritSubjekt: (Long?) -> Unit) {
    val vzhled by vm.vzhled.collectAsStateWithLifecycle()
    val subjekty by vm.subjekty.collectAsStateWithLifecycle()
    val fronta by vm.stavFronty.collectAsStateWithLifecycle()

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Nadpis("Subjekty")
        subjekty.forEach { s ->
            val dnu = AppViewModel.dnuDoKonce(s.cert_platnost_do)
            ListItem(
                headlineContent = { Text(s.nazev) },
                supportingContent = {
                    Text(
                        "${s.dic} · jednotka ${s.id_jednotky} · pokladna ${s.id_pokl}\n" + when {
                            s.jeUkazka -> "Ukázka – tržby se nikam neposílají"
                            s.cert_alias == null -> "Bez certifikátu"
                            dnu != null && dnu < 0 -> "Certifikát vypršel!"
                            dnu != null && dnu <= 30 -> "Certifikát vyprší za $dnu dní"
                            else -> "Certifikát platí"
                        },
                    )
                },
                leadingContent = { Icon(Icons.Filled.Store, null) },
                modifier = Modifier.selectable(selected = false, onClick = { otevritSubjekt(s.id) }),
            )
        }
        TextButton(onClick = { otevritSubjekt(null) }) {
            Icon(Icons.Filled.Add, null)
            Spacer(Modifier.size(8.dp))
            Text("Přidat subjekt")
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        Nadpis("Fronta odesílání")
        Text(
            if (fronta.cekajicich == 0L) "Všechny tržby jsou odeslané." else "Čeká na odeslání: ${fronta.cekajicich}",
            modifier = Modifier.padding(vertical = 4.dp),
        )
        if (fronta.cekajicich > 0) OutlinedButton(onClick = vm::odeslatFrontuTed) { Text("Odeslat teď") }
        // Stav se přečte znovu po návratu ze systémového nastavení.
        var povoleno by remember { mutableStateOf(vm.notifikacePovoleny()) }
        LifecycleResumeEffect(Unit) {
            povoleno = vm.notifikacePovoleny()
            onPauseOrDispose {}
        }
        val kontext = LocalContext.current
        if (povoleno) {
            Text(
                "Upozornění v telefonu jsou zapnutá: tržby neodeslané přes 24 hodin, odmítnuté tržby, vypršení certifikátu.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        } else {
            Text(
                "Upozornění v telefonu jsou vypnutá – o neodeslané nebo odmítnuté tržbě se dozvíte, jen když appku otevřete.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            OutlinedButton(onClick = {
                kontext.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, kontext.packageName),
                )
            }) { Text("Zapnout upozornění") }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        ExportSekce(zvm, subjekty.filterNot { it.jeUkazka })
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        ZalohaSekce(zvm)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        Nadpis("Vzhled")
        Vzhled.entries.forEach { v ->
            Row(
                Modifier.fillMaxWidth().selectable(selected = vzhled == v, onClick = { vm.nastavitVzhled(v) }, role = Role.RadioButton)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = vzhled == v, onClick = null)
                Spacer(Modifier.size(12.dp))
                Text(v.popis)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        Nadpis("O aplikaci")
        Text(
            "EET Appka ${BuildConfigInfo.verze}\nZdarma, bez reklam, open source (GPL-3.0). " +
                "Data zůstávají v telefonu; ven jdou jen na Finanční správu a do šifrované zálohy na Google Drive, pokud ji zapnete.\n" +
                "Není to oficiální aplikace Finanční správy; tržby posílá na její veřejné rozhraní EET 2.0.\n" +
                "Aplikaci pečlivě testujeme a dál se o ni staráme. Za evidenci tržeb ze zákona odpovídá podnikatel, " +
                "proto aplikace upozorní na každou tržbu, která se neodeslala. Podmínky užití: licence GPL-3.0.",
            style = MaterialTheme.typography.bodySmall,
        )
        val odkazy = LocalUriHandler.current
        Row {
            TextButton(onClick = { odkazy.openUri(ZASADY_URL) }) { Text("Ochrana soukromí") }
            TextButton(onClick = { odkazy.openUri(REPO_URL) }) { Text("Zdrojový kód") }
        }
    }
}

private const val ZASADY_URL = "https://gabauer.cz/soukromi.html"
private const val REPO_URL = "https://github.com/HonzaGabauer/EET-appka"

@Composable
fun Nadpis(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
}
