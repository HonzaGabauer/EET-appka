package cz.eet.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.eet.data.Spayd
import cz.eet.data.StavFronty
import cz.eet.data.ZpusobPlatby
import cz.eet.data.dalsiPoradCis

private val ZPUSOBY = listOf(ZpusobPlatby.HOTOVE to "Hotově", ZpusobPlatby.KARTA to "Karta", ZpusobPlatby.QR to "QR")

@Composable
fun PokladnaScreen(vm: AppViewModel, modifier: Modifier, otevritSubjekt: (Long?) -> Unit) {
    val subjekty by vm.subjekty.collectAsStateWithLifecycle()
    val subjekt by vm.subjekt.collectAsStateWithLifecycle()
    val fronta by vm.stavFronty.collectAsStateWithLifecycle()
    val vysledek by vm.vysledek.collectAsStateWithLifecycle()
    val odesilani by vm.odesilani.collectAsStateWithLifecycle()

    var text by rememberSaveable { mutableStateOf("") }
    val vstup = CastkaVstup(text)
    var zpusob by rememberSaveable { mutableStateOf(ZpusobPlatby.HOTOVE) }
    var potvrditQr by rememberSaveable { mutableStateOf(false) }

    val s = subjekt
    if (s == null) {
        Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Vítejte", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Nejdřív přidejte podnikatele (subjekt): DIČ, číslo evidenční jednotky, označení pokladny a certifikát EET.",
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = { otevritSubjekt(null) }) { Text("Přidat subjekt") }
        }
        return
    }

    fun evidovat() {
        val h = vstup.halere ?: return
        vm.evidovat(h, zpusob)
        text = ""
    }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        VyberSubjektu(subjekty.map { it.id to it.nazev }, s.id, s.nazev, vm::vybratSubjekt)
        if (s.cert_alias == null) {
            Upozorneni("Subjekt nemá certifikát – tržby se uloží, ale neodešlou.", Icons.Filled.Warning) { otevritSubjekt(s.id) }
        }
        FrontaBanner(fronta)

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val v = vysledek
            if (v != null && text.isEmpty()) {
                VysledekKarta(v, vm::zavritVysledek)
            } else {
                Text(
                    vstup.zobrazeni + " Kč",
                    fontSize = 56.sp,
                    fontWeight = FontWeight.Light,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Klavesnice(
            stisk = { text = vstup.stisk(it).text; if (vysledek != null) vm.zavritVysledek() },
            smazat = { text = vstup.smazat().text },
            vymazat = { text = "" },
        )
        Spacer(Modifier.height(12.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ZPUSOBY.forEachIndexed { i, (z, popis) ->
                SegmentedButton(
                    selected = zpusob == z,
                    onClick = { zpusob = z },
                    shape = SegmentedButtonDefaults.itemShape(i, ZPUSOBY.size),
                ) { Text(popis) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { if (zpusob == ZpusobPlatby.QR) potvrditQr = true else evidovat() },
            enabled = (vstup.halere ?: 0) > 0 && !odesilani,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            if (odesilani) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Text("Evidovat tržbu", fontSize = 18.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (potvrditQr) {
        val castka = vstup.halere ?: 0
        // Zpráva pro příjemce = pořadové číslo, které tržba dostane (řada subjektu).
        val poradCis = s.dalsiPoradCis
        val spayd = remember(s.iban, castka, poradCis) {
            s.iban?.let { runCatching { Spayd.platba(it, castka, poradCis, poradCis) }.getOrNull() }
        }
        AlertDialog(
            onDismissRequest = { potvrditQr = false },
            title = { Text("QR platba ${Format.kc(castka)}") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (spayd != null) {
                        QrKod(spayd, Modifier.padding(horizontal = 8.dp))
                        Text("Zpráva pro příjemce: $poradCis", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            "Subjekt nemá vyplněný platný IBAN, QR kód nejde vytvořit. Doplňte ho v Nastavení → subjekt.",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text("Tržba se zaeviduje až po potvrzení, že platba proběhla.")
                }
            },
            confirmButton = { TextButton(onClick = { potvrditQr = false; evidovat() }) { Text("Zaplaceno") } },
            dismissButton = { TextButton(onClick = { potvrditQr = false }) { Text("Zrušit") } },
        )
    }
}

@Composable
private fun VyberSubjektu(seznam: List<Pair<Long, String>>, vybrany: Long, nazev: String, vybrat: (Long) -> Unit) {
    var otevreno by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        TextButton(onClick = { otevreno = true }, enabled = seznam.size > 1) {
            Text(nazev, style = MaterialTheme.typography.titleMedium)
            if (seznam.size > 1) Icon(Icons.Filled.ArrowDropDown, null)
        }
        DropdownMenu(expanded = otevreno, onDismissRequest = { otevreno = false }) {
            seznam.forEach { (id, n) ->
                DropdownMenuItem(
                    text = { Text(n, fontWeight = if (id == vybrany) FontWeight.Bold else null) },
                    onClick = { vybrat(id); otevreno = false },
                )
            }
        }
    }
}

@Composable
private fun FrontaBanner(f: StavFronty) {
    when {
        f.lhutaPrekrocena -> Upozorneni(
            "${f.cekajicich} tržeb čeká přes 48 hodin – uplynula lhůta pro dodatečné odeslání. Zkontrolujte připojení.",
            Icons.Filled.Error,
            barva = MaterialTheme.colorScheme.errorContainer,
        )
        f.varovat -> Upozorneni(
            "${f.cekajicich} tržeb čeká na odeslání přes 24 hodin. Lhůta je 48 hodin – připojte telefon k internetu.",
            Icons.Filled.Warning,
            barva = MaterialTheme.colorScheme.errorContainer,
        )
        f.cekajicich > 0 -> Text(
            "Čeká na odeslání: ${f.cekajicich}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
fun Upozorneni(
    text: String,
    ikona: androidx.compose.ui.graphics.vector.ImageVector,
    barva: Color = MaterialTheme.colorScheme.secondaryContainer,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        color = barva,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        onClick = onClick ?: {},
        enabled = onClick != null,
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ikona, null)
            Spacer(Modifier.size(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun VysledekKarta(v: VysledekEvidence, zavrit: () -> Unit) {
    val (barva, ikona, nadpis, popis) = when (v) {
        is VysledekEvidence.Odeslano -> Ctverice(
            barvaOdeslano(), Icons.Filled.CheckCircle, "Odesláno",
            "POK ${v.pok}" + if (v.test) "\nTestovací prostředí – není platné potvrzení!" else "",
        )
        is VysledekEvidence.Ceka -> Ctverice(
            barvaCeka(), Icons.Filled.Schedule, "Uloženo, čeká na odeslání",
            listOfNotNull(kratkyDuvod(v.duvod), "Odešle se automaticky, jakmile bude EET dostupná.").joinToString("\n"),
        )
        is VysledekEvidence.Chyba -> Ctverice(MaterialTheme.colorScheme.error, Icons.Filled.Error, "Chyba", v.text)
    }
    Card(
        onClick = zavrit,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(ikona, null, tint = barva, modifier = Modifier.size(48.dp))
            Text(Format.kc(v.castka), style = MaterialTheme.typography.headlineMedium)
            Text(nadpis, style = MaterialTheme.typography.titleMedium, color = barva)
            if (v is VysledekEvidence.Odeslano) Text("č. ${v.poradCis}", style = MaterialTheme.typography.bodySmall)
            if (v is VysledekEvidence.Ceka) Text("č. ${v.poradCis}", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(4.dp))
            Text(popis, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Důvod čekání pro kartu – bez technického detailu (ten je v detailu tržby). */
internal fun kratkyDuvod(duvod: String?): String? = when {
    duvod == null -> null
    duvod.startsWith("Spojení s EET selhalo: ") -> duvod.removePrefix("Spojení s EET selhalo: ").substringBefore(" (").trimEnd('.') + "."
    duvod.startsWith("EET dočasně nedostupná") -> "EET je dočasně nedostupná."
    else -> "EET neodpověděla."
}

private data class Ctverice(
    val barva: Color,
    val ikona: androidx.compose.ui.graphics.vector.ImageVector,
    val nadpis: String,
    val popis: String,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Klavesnice(stisk: (Char) -> Unit, smazat: () -> Unit, vymazat: () -> Unit) {
    val radky = listOf("123", "456", "789", ",0<")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        radky.forEach { radek ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                radek.forEach { c ->
                    val m = Modifier.weight(1f).height(60.dp)
                    if (c == '<') {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = m.combinedClickable(onClick = smazat, onLongClick = vymazat),
                        ) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.AutoMirrored.Filled.Backspace, "Smazat") }
                        }
                    } else {
                        FilledTonalButton(onClick = { stisk(c) }, modifier = m, shape = MaterialTheme.shapes.medium) {
                            Text(c.toString(), fontSize = 24.sp)
                        }
                    }
                }
            }
        }
    }
}

/** Barvy stavů – ve tmavém režimu světlejší kvůli kontrastu. */
@Composable
fun barvaOdeslano(): Color = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFF81C784) else Color(0xFF2E7D32)

@Composable
fun barvaCeka(): Color = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFFFFB74D) else Color(0xFFEF6C00)
