package cz.eet.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.eet.data.Pokladna
import cz.eet.data.StavTrzby
import cz.eet.data.ZpusobPlatby
import cz.eet.data.db.SouctyPoDnech
import cz.eet.data.db.Trzba
import cz.eet.data.Dph
import cz.eet.data.SouhrnSazby
import cz.eet.data.rozpisDph
import cz.eet.data.jeUkazka
import cz.eet.data.stavTrzby
import java.time.Instant

@Composable
fun TrzbyScreen(vm: AppViewModel, modifier: Modifier) {
    val den by vm.den.collectAsStateWithLifecycle()
    val filtr by vm.filtr.collectAsStateWithLifecycle()
    val subjekty by vm.subjekty.collectAsStateWithLifecycle()
    val trzby by vm.trzbyDne.collectAsStateWithLifecycle()
    val soucty by vm.souctyDne.collectAsStateWithLifecycle()
    val dnes = Pokladna.den(Instant.now())

    var storno by remember { mutableStateOf<Trzba?>(null) }
    var detail by remember { mutableStateOf<Trzba?>(null) }
    val stornovane = trzby.mapNotNull { it.storno_k }.toSet()

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = { vm.posunoutDen(-1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Předchozí den") }
            TextButton(onClick = vm::dnes, modifier = Modifier.weight(1f)) {
                Text(Format.den(den, dnes), style = MaterialTheme.typography.titleMedium)
            }
            IconButton(onClick = { vm.posunoutDen(1) }, enabled = den < dnes) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Další den")
            }
        }
        if (subjekty.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selected = filtr == null, onClick = { vm.filtrovat(null) }, label = { Text("Vše") }) }
                items(subjekty, key = { it.id }) { s ->
                    FilterChip(selected = filtr == s.id, onClick = { vm.filtrovat(s.id) }, label = { Text(s.nazev) })
                }
            }
        }
        if (filtr == null && subjekty.size > 1 && subjekty.any { it.jeUkazka }) {
            Text(
                "Ukázkové tržby se do „Vše“ nepočítají – najdete je pod filtrem Ukázka.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Soucty(soucty, Dph.souhrn(trzby))
        Spacer(Modifier.size(8.dp))
        if (trzby.isEmpty()) {
            Text("Žádné tržby.", modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center)
        }
        // Nová tržba přibude nahoru. LazyColumn by si jinak držel pozici na dosud první položce
        // a novinka by zůstala schovaná nad okrajem – proto při změně nejnovější tržby nahoru.
        val seznam = rememberLazyListState()
        LaunchedEffect(trzby.firstOrNull()?.id) { seznam.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), state = seznam) {
            items(trzby, key = { it.id }) { t ->
                RadekTrzby(
                    t,
                    stornovana = t.id in stornovane,
                    nazevSubjektu = subjekty.firstOrNull { it.id == t.subjekt_id }?.nazev.takeIf { filtr == null && subjekty.size > 1 },
                    klik = { detail = t },
                    dlouhyKlik = { if (t.storno_k == null && t.castka > 0 && t.id !in stornovane) storno = t },
                )
                HorizontalDivider()
            }
            item { Text("Podržením tržbu stornujete.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp)) }
        }
    }

    storno?.let { t ->
        AlertDialog(
            onDismissRequest = { storno = null },
            title = { Text("Stornovat tržbu?") },
            text = { Text("Tržba č. ${t.porad_cis} na ${Format.kc(t.castka)} se stornuje novým záznamem se zápornou částkou. Původní tržba zůstane.") },
            confirmButton = { TextButton(onClick = { vm.stornovat(t); storno = null }) { Text("Stornovat") } },
            dismissButton = { TextButton(onClick = { storno = null }) { Text("Zpět") } },
        )
    }
    detail?.let { t ->
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text("Tržba č. ${t.porad_cis}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(Format.kc(t.castka) + " · " + zpusobText(t.zpusob_platby))
                    t.rozpisDph.forEach { c ->
                        Text(
                            "${c.sazba} %: ${Format.kc(c.castka)} (základ ${Format.kc(c.zaklad)}, DPH ${Format.kc(c.dan)})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text("Čas: ${Format.datumCas(t.dat_trzby_ms)}")
                    Text("Stav: ${stavText(t.stavTrzby)}")
                    t.pok?.let { Text("POK: $it" + if (t.pok_test == 1L) " (testovací)" else "") }
                    if (t.pocet_pokusu > 0) Text("Pokusů o odeslání: ${t.pocet_pokusu}")
                    t.posledni_chyba?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    t.varovani?.let { Text("Varování EET: $it") }
                    t.storno_k?.let { Text("Storno tržby #$it") }
                }
            },
            confirmButton = {
                if (t.stavTrzby == StavTrzby.CHYBA) {
                    TextButton(onClick = { vm.znovuOdeslat(t); detail = null }) { Text("Odeslat znovu") }
                } else {
                    TextButton(onClick = { detail = null }) { Text("Zavřít") }
                }
            },
            dismissButton = if (t.stavTrzby == StavTrzby.CHYBA) ({ TextButton(onClick = { detail = null }) { Text("Zavřít") } }) else null,
        )
    }
}

@Composable
private fun Soucty(s: SouctyPoDnech?, dph: List<SouhrnSazby>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Celkem", style = MaterialTheme.typography.titleMedium)
                Text(Format.kc(s?.celkem ?: 0), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.size(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SouctovaPolozka("Hotově", s?.hotove ?: 0)
                SouctovaPolozka("Karta", s?.karta ?: 0)
                SouctovaPolozka("QR", s?.qr ?: 0)
            }
            // U plátce DPH: rozpis dne podle sazeb (cena vč. DPH · základ · daň).
            if (dph.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                dph.forEach { d ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${d.sazba} %", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                        Text(
                            "${Format.kc(d.castka)} · základ ${Format.kc(d.zaklad)} · DPH ${Format.kc(d.dan)}",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f).padding(start = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SouctovaPolozka(popis: String, halere: Long) {
    Column {
        Text(popis, style = MaterialTheme.typography.bodySmall)
        Text(Format.kc(halere), style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RadekTrzby(t: Trzba, stornovana: Boolean, nazevSubjektu: String?, klik: () -> Unit, dlouhyKlik: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = klik, onLongClick = dlouhyKlik).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StavIkona(t.stavTrzby)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("${Format.cas(t.dat_trzby_ms)} · č. ${t.porad_cis}", style = MaterialTheme.typography.bodyMedium)
            val popis = buildList {
                add(zpusobText(t.zpusob_platby))
                if (t.storno_k != null) add("storno")
                if (stornovana) add("stornováno")
                if (t.pok_test == 1L) add("testovací POK")
                if (t.stavTrzby == StavTrzby.UKAZKA) add("ukázka, neodesláno")
                nazevSubjektu?.let { add(it) }
            }.joinToString(" · ")
            Text(popis, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            Format.kc(t.castka),
            style = MaterialTheme.typography.titleMedium,
            color = if (t.castka < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun StavIkona(s: StavTrzby) = when (s) {
    StavTrzby.ODESLANO -> Icon(Icons.Filled.CheckCircle, "Odesláno", tint = barvaOdeslano())
    StavTrzby.CEKA -> Icon(Icons.Filled.Schedule, "Čeká", tint = barvaCeka())
    StavTrzby.CHYBA -> Icon(Icons.Filled.Error, "Chyba", tint = MaterialTheme.colorScheme.error)
    StavTrzby.UKAZKA -> Icon(Icons.Filled.Info, "Ukázka", tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun stavText(s: StavTrzby) = when (s) {
    StavTrzby.ODESLANO -> "odesláno"
    StavTrzby.CEKA -> "čeká na odeslání"
    StavTrzby.CHYBA -> "chyba"
    StavTrzby.UKAZKA -> "ukázka – neodesláno, bez POK"
}

private fun zpusobText(z: String) = when (runCatching { ZpusobPlatby.valueOf(z) }.getOrNull()) {
    ZpusobPlatby.HOTOVE -> "hotově"
    ZpusobPlatby.KARTA -> "kartou"
    ZpusobPlatby.QR -> "QR"
    null -> z
}
