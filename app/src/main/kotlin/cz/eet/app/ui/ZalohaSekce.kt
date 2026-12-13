package cz.eet.app.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.eet.core.EetFormat
import cz.eet.data.DriveZaloha
import cz.eet.data.ZalohaDb
import cz.eet.data.ZalohaFormat
import cz.eet.data.db.Subjekt
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private enum class Obdobi(val popis: String) { TENTO_MESIC("Tento měsíc"), MINULY_MESIC("Minulý měsíc"), LETOS("Letos"), VLASTNI("Vlastní…") }

/** Export tržeb do CSV: subjekt + období → sdílení souboru (e-mail, Drive, účetní…). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSekce(zvm: ZalohaViewModel, subjekty: List<Subjekt>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var otevreno by rememberSaveable { mutableStateOf(false) }
    var subjektId by rememberSaveable { mutableStateOf<Long?>(null) }
    var obdobi by rememberSaveable { mutableStateOf(Obdobi.MINULY_MESIC) }
    var vlastniOd by rememberSaveable { mutableStateOf<String?>(null) }
    var vlastniDo by rememberSaveable { mutableStateOf<String?>(null) }
    var vyberData by remember { mutableStateOf(false) }

    Nadpis("Export pro účetní")
    Text("Tržby subjektu za období jako CSV (otevře Excel i účetní programy).", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { otevreno = true }, enabled = subjekty.isNotEmpty(), modifier = Modifier.padding(top = 8.dp)) {
        Text("Exportovat CSV")
    }

    if (!otevreno) return
    val dnes = LocalDate.now(EetFormat.PRAGUE)
    val (od, do_) = when (obdobi) {
        Obdobi.TENTO_MESIC -> dnes.withDayOfMonth(1) to dnes
        Obdobi.MINULY_MESIC -> dnes.minusMonths(1).withDayOfMonth(1).let { it to it.plusMonths(1).minusDays(1) }
        Obdobi.LETOS -> dnes.withDayOfYear(1) to dnes
        Obdobi.VLASTNI -> (vlastniOd?.let(LocalDate::parse) ?: dnes) to (vlastniDo?.let(LocalDate::parse) ?: dnes)
    }
    val vybrany = subjekty.firstOrNull { it.id == subjektId } ?: subjekty.first()

    AlertDialog(
        onDismissRequest = { otevreno = false },
        title = { Text("Export CSV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (subjekty.size > 1) {
                    subjekty.forEach { s ->
                        Row(
                            Modifier.fillMaxWidth().selectable(s.id == vybrany.id, role = Role.RadioButton) { subjektId = s.id },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = s.id == vybrany.id, onClick = null)
                            Spacer(Modifier.size(8.dp))
                            Text(s.nazev)
                        }
                    }
                } else {
                    Text(vybrany.nazev, style = MaterialTheme.typography.titleSmall)
                }
                Obdobi.entries.chunked(2).forEach { radek ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        radek.forEach { o ->
                            FilterChip(
                                selected = obdobi == o,
                                onClick = { obdobi = o; if (o == Obdobi.VLASTNI) vyberData = true },
                                label = { Text(o.popis) },
                            )
                        }
                    }
                }
                Text("${Format.datum(od)} – ${Format.datum(do_)}")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    zvm.exportCsv(vybrany.id, od, do_)?.let {
                        context.startActivity(Intent.createChooser(it, "Odeslat export"))
                        otevreno = false
                    }
                }
            }) { Text("Sdílet CSV") }
        },
        dismissButton = { TextButton(onClick = { otevreno = false }) { Text("Zavřít") } },
    )

    if (vyberData) {
        val stav = rememberDateRangePickerState(
            initialSelectedStartDateMillis = od.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            initialSelectedEndDateMillis = do_.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { vyberData = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val d = { ms: Long -> Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                        stav.selectedStartDateMillis?.let { vlastniOd = d(it) }
                        vlastniDo = (stav.selectedEndDateMillis ?: stav.selectedStartDateMillis)?.let(d)
                        vyberData = false
                    },
                    enabled = stav.selectedStartDateMillis != null,
                ) { Text("Vybrat") }
            },
            dismissButton = { TextButton(onClick = { vyberData = false }) { Text("Zrušit") } },
        ) {
            DateRangePicker(stav, title = { Text("Období exportu", Modifier.padding(16.dp)) }, modifier = Modifier.weight(1f))
        }
    }
}

/** Šifrovaná záloha: heslo, Google Drive (ručně + denně), soubor, obnova. */
@Composable
fun ZalohaSekce(zvm: ZalohaViewModel) {
    val maHeslo by zvm.maHeslo.collectAsStateWithLifecycle()
    val denni by zvm.denniZaloha.collectAsStateWithLifecycle()
    val stav by zvm.stavZalohy.collectAsStateWithLifecycle()
    val pracuji by zvm.pracuji.collectAsStateWithLifecycle()
    val souhlas by zvm.souhlas.collectAsStateWithLifecycle()
    val obnova by zvm.obnova.collectAsStateWithLifecycle()
    val maPojistku by zvm.maPojistku.collectAsStateWithLifecycle()
    var nastavitHeslo by remember { mutableStateOf(false) }

    val souhlasLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) zvm.souhlasVysledek(r.data) else zvm.souhlasZrusen()
    }
    androidx.compose.runtime.LaunchedEffect(souhlas) {
        souhlas?.let { souhlasLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }
    val doSouboru = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let(zvm::ulozitDoSouboru)
    }
    val zeSouboru = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(zvm::nacistZeSouboru)
    }

    Nadpis("Záloha")
    Text(
        "Šifrovaná záloha tržeb, subjektů i certifikátů. Bez hesla zálohy ji nikdo nepřečte – ani Google; " +
            "heslo nejde obnovit, poznamenejte si ho.",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        when {
            stav.neuplna && stav.posledniMs != null ->
                "Poslední záloha na Google Drive: ${Format.datumCas(stav.posledniMs!!)} – neúplná. ${stav.chyba}"
            stav.chyba != null -> "Poslední záloha selhala: ${stav.chyba}"
            stav.posledniMs != null -> "Poslední záloha na Google Drive: ${Format.datumCas(stav.posledniMs!!)}"
            else -> "Na Google Drive zatím zálohováno nebylo."
        },
        color = if (stav.chyba != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    pracuji?.let {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(12.dp))
            Text(it)
        }
    }
    val volno = pracuji == null
    if (!maHeslo) {
        OutlinedButton(onClick = { nastavitHeslo = true }) { Text("Nastavit heslo zálohy") }
    } else {
        Row(
            Modifier.fillMaxWidth().selectable(denni, enabled = volno, role = Role.Switch) { zvm.nastavitDenniZalohu(!denni) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Denně zálohovat na Google Drive", Modifier.weight(1f))
            Switch(checked = denni, onCheckedChange = null, enabled = volno)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = zvm::zalohovatNaDrive, enabled = volno) { Text("Zálohovat teď") }
            OutlinedButton(onClick = { doSouboru.launch("eet-zaloha-${LocalDate.now()}.bin") }, enabled = volno) { Text("Do souboru") }
        }
        TextButton(onClick = { nastavitHeslo = true }, enabled = volno) { Text("Změnit heslo zálohy") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = zvm::obnovitZDrive, enabled = volno) { Text("Obnovit z Google Drive") }
        TextButton(onClick = { zeSouboru.launch(arrayOf("*/*")) }, enabled = volno) { Text("Obnovit ze souboru") }
    }
    if (maPojistku) TextButton(onClick = zvm::obnovitPojistku, enabled = volno) { Text("Vrátit data před obnovou") }

    if (nastavitHeslo) HesloDialog(zvm) { nastavitHeslo = false }

    when (val o = obnova) {
        is ZalohaViewModel.Obnova.VyberDrive -> AlertDialog(
            onDismissRequest = zvm::zrusitObnovu,
            title = { Text("Kterou zálohu obnovit?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Na Google Drive se drží posledních ${DriveZaloha.HISTORIE} záloh z každého zařízení.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    o.zalohy.forEach { f ->
                        val kdo = when {
                            zvm.jeTotoZarizeni(f) -> "tento telefon"
                            f.zarizeni != null -> f.zarizeni
                            else -> "starší verze appky"
                        }
                        TextButton(onClick = { zvm.stahnoutZDrive(f) }, enabled = volno, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(f.zmeneno?.let { Format.datumCas(it.toEpochMilli()) } ?: "neznámé datum")
                                Text(
                                    kdo + (f.velikost?.let { " · ${(it + 1023) / 1024} kB" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = zvm::zrusitObnovu) { Text("Zrušit") } },
        )
        is ZalohaViewModel.Obnova.Heslo -> {
            var heslo by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = zvm::zrusitObnovu,
                title = { Text("Heslo zálohy") },
                text = {
                    Column {
                        Text("Zadejte heslo, kterým byla záloha vytvořena.")
                        PoleHesla(heslo, { heslo = it }, "Heslo")
                        o.chyba?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = { TextButton(onClick = { zvm.rozsifrovat(heslo) }, enabled = heslo.isNotEmpty() && volno) { Text("Otevřít") } },
                dismissButton = { TextButton(onClick = zvm::zrusitObnovu) { Text("Zrušit") } },
            )
        }
        is ZalohaViewModel.Obnova.Potvrdit -> AlertDialog(
            onDismissRequest = zvm::zrusitObnovu,
            title = { Text("Obnovit data ze zálohy?") },
            text = {
                val d = o.dopad
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Záloha z ${Format.datumCas(o.obsah.vytvoreno.toEpochMilli())}: " +
                            Format.pocet(o.obsah.pocetSubjektu, "subjekt", "subjekty", "subjektů") + ", " +
                            Format.pocet(o.obsah.pocetTrzeb, "tržba", "tržby", "tržeb") + ", " +
                            Format.pocet(o.obsah.certifikaty.size, "certifikát", "certifikáty", "certifikátů") + ".",
                    )
                    Text("Všechna současná data v telefonu se nahradí zálohou.")
                    if (d.neodeslanychNavic > 0) {
                        Text(ZalohaDb.zakazanoNeodeslane(d.neodeslanychNavic), color = MaterialTheme.colorScheme.error)
                    } else if (d.trzebNavic > 0) {
                        Text(
                            "V telefonu je ${Format.pocet(d.trzebNavic, "tržba", "tržby", "tržeb")}, které v záloze nejsou – obnova je " +
                                "smaže (do EET už odešly).",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (d.bezCertifikatu.isNotEmpty()) {
                        Text("Záloha neobsahuje certifikát: ${d.bezCertifikatu.joinToString()}. Po obnově ho nahrajte znovu.")
                    }
                    Text(
                        "Současná data se před obnovou uloží do pojistky v telefonu (stejné heslo); vrátit je jde " +
                            "v Nastavení → Záloha → „Vrátit data před obnovou“.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                if (o.dopad.neodeslanychNavic == 0) TextButton(onClick = zvm::potvrditObnovu) { Text("Obnovit") }
            },
            dismissButton = {
                TextButton(onClick = zvm::zrusitObnovu) { Text(if (o.dopad.neodeslanychNavic > 0) "Zavřít" else "Zrušit") }
            },
        )
        null -> Unit
    }
}

@Composable
private fun HesloDialog(zvm: ZalohaViewModel, zavrit: () -> Unit) {
    var h1 by remember { mutableStateOf("") }
    var h2 by remember { mutableStateOf("") }
    var chyba by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text("Heslo zálohy") },
        text = {
            Column {
                Text("Aspoň ${ZalohaFormat.MIN_DELKA_HESLA} znaků. Bez hesla zálohu obnovit nepůjde.", style = MaterialTheme.typography.bodySmall)
                PoleHesla(h1, { h1 = it }, "Heslo")
                PoleHesla(h2, { h2 = it }, "Heslo znovu")
                chyba?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                chyba = zvm.nastavitHeslo(h1, h2)
                if (chyba == null) zavrit()
            }) { Text("Uložit") }
        },
        dismissButton = { TextButton(onClick = zavrit) { Text("Zrušit") } },
    )
}

@Composable
private fun PoleHesla(hodnota: String, zmena: (String) -> Unit, popis: String) {
    OutlinedTextField(
        hodnota, zmena, label = { Text(popis) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}
