package cz.eet.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.eet.core.EetEnvironment
import cz.eet.data.VysledekOvereni
import cz.eet.data.sazbyDph
import cz.eet.data.bereKarty
import cz.eet.data.jeUkazka
import cz.eet.data.platceDph
import cz.eet.data.Dph
import cz.eet.data.Spayd
import androidx.compose.ui.Alignment
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Row
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Úprava subjektu: údaje pro EET, IBAN, certifikát a test nastavení. [puvodniId] null = nový. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubjektScreen(vm: AppViewModel, puvodniId: Long?, zavrit: () -> Unit) {
    val subjekty by vm.subjekty.collectAsStateWithLifecycle()
    var id by rememberSaveable { mutableStateOf(puvodniId) }
    val s = id?.let { i -> subjekty.firstOrNull { it.id == i } }

    var nazev by rememberSaveable { mutableStateOf(s?.nazev ?: "") }
    var dic by rememberSaveable { mutableStateOf(s?.dic ?: "CZ") }
    var jednotka by rememberSaveable { mutableStateOf(s?.id_jednotky?.toString() ?: "") }
    var pokladna by rememberSaveable { mutableStateOf(s?.id_pokl ?: "1") }
    // Český účet ukazujeme jako číslo účtu, IBAN se z něj spočítá při uložení.
    var iban by rememberSaveable { mutableStateOf(s?.iban?.let { Spayd.cisloUctu(it) ?: it } ?: "") }
    var platceDph by rememberSaveable { mutableStateOf(s?.platceDph ?: false) }
    var bereKarty by rememberSaveable { mutableStateOf(s?.bereKarty ?: true) }
    var sazbyDph by rememberSaveable { mutableStateOf(Dph.sazbyText(s?.sazbyDph ?: Dph.VYCHOZI_SAZBY)) }
    var chyba by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }

    var soubor by remember { mutableStateOf<Uri?>(null) }
    var heslo by remember { mutableStateOf("") }
    var pracuji by remember { mutableStateOf(false) }
    var overeni by remember { mutableStateOf<VysledekOvereni?>(null) }
    var smazat by remember { mutableStateOf(false) }
    val ukazka = s?.jeUkazka == true
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    val cert = remember(s?.cert_alias) { mutableStateOf<cz.eet.app.CertStore.Info?>(null) }
    androidx.compose.runtime.LaunchedEffect(s?.cert_alias) {
        cert.value = withContext(Dispatchers.IO) { vm.infoCertifikatu(s?.cert_alias) }
    }

    val vyber = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> soubor = uri }

    fun ulozit(potom: (Long) -> Unit = {}) {
        focus.clearFocus()
        scope.launch {
            val (nove, err) = vm.ulozitSubjekt(id, nazev, dic, jednotka, pokladna, iban, platceDph, sazbyDph, bereKarty)
            chyba = err
            if (nove != null) {
                id = nove
                info = "Uloženo."
                potom(nove)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (puvodniId == null && s == null) "Nový subjekt" else "Subjekt") },
                navigationIcon = { IconButton(onClick = zavrit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (ukazka) {
                Upozorneni(
                    "Ukázkový subjekt: tržby se ukládají jen v telefonu, nikam se neposílají a nemají POK. " +
                        "Pro skutečnou evidenci přidejte svůj subjekt s certifikátem; ukázku pak smažte dole.",
                    Icons.Filled.Info,
                )
            }
            OutlinedTextField(nazev, { nazev = it }, label = { Text("Název") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                dic, { dic = it.uppercase() }, label = { Text("DIČ") }, singleLine = true,
                supportingText = { Text("CZ a 8–10 číslic") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                jednotka, { jednotka = it.filter(Char::isDigit) }, label = { Text("Číslo evidenční jednotky") }, singleLine = true,
                supportingText = { Text("Přidělené v DIS+ / MOJE daně") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                pokladna, { pokladna = it }, label = { Text("Označení pokladny") }, singleLine = true,
                supportingText = { Text("Libovolné, max. 20 znaků bez diakritiky") },
                modifier = Modifier.fillMaxWidth(),
            )
            val vysledek = remember(iban) {
                iban.trim().takeIf { it.isNotEmpty() }?.let { runCatching { Spayd.normalizovatIban(it) } }
            }
            OutlinedTextField(
                iban, { iban = it }, label = { Text("Číslo účtu nebo IBAN pro QR platby (nepovinné)") }, singleLine = true,
                supportingText = {
                    Text(
                        when {
                            vysledek == null -> "Např. 19-2000145399/0800 nebo IBAN CZ65…"
                            vysledek.isSuccess -> "IBAN: " + vysledek.getOrThrow().chunked(4).joinToString(" ")
                            else -> vysledek.exceptionOrNull()?.message ?: "Neplatné číslo účtu"
                        },
                    )
                },
                isError = vysledek?.isFailure == true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Přijímá platební karty")
                    Text(
                        "Když ne, pokladna nenabízí platbu kartou.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = bereKarty, onCheckedChange = { bereKarty = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Plátce DPH")
                    Text(
                        "Tržby se rozepíšou podle sazeb pro účetní. Do EET se DPH neposílá.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = platceDph, onCheckedChange = { platceDph = it })
            }
            if (platceDph) {
                OutlinedTextField(
                    sazbyDph, { sazbyDph = it }, label = { Text("Sazby DPH v %") }, singleLine = true,
                    supportingText = { Text("Oddělené čárkou, první je výchozí – např. 21, 12 (hospoda: 12, 21)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            chyba?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            info?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Button(onClick = { ulozit() }, modifier = Modifier.fillMaxWidth()) { Text("Uložit") }

            // Ukázkový subjekt certifikát nemá a nic neposílá – sekci certifikátu nezobrazuje.
            if (!ukazka) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Nadpis("Certifikát EET")
                val c = cert.value
                if (s?.cert_alias == null || c == null) {
                    Text("Certifikát není nahraný. Stáhněte si ho zdarma v DIS+ / na portálu EET (soubor .p12).")
                } else {
                    Text("Vydán pro: ${c.eic ?: "?"}\nPlatí do: ${Format.datumCas(c.platnostDo.toEpochMilli())}")
                    if (c.prostredi == EetEnvironment.PLAYGROUND) {
                        Upozorneni("Testovací certifikát (playground) – tržby nebudou platně evidované.", Icons.Filled.Warning)
                    }
                    if (c.eic != null && s.dic != c.eic) {
                        Upozorneni("DIČ subjektu (${s.dic}) neodpovídá certifikátu (${c.eic}).", Icons.Filled.Warning)
                    }
                    val dnu = AppViewModel.dnuDoKonce(s.cert_platnost_do)
                    if (dnu != null && dnu <= 30) {
                        Upozorneni(if (dnu < 0) "Certifikát vypršel." else "Certifikát vyprší za $dnu dní.", Icons.Filled.Warning)
                    }
                }
                OutlinedButton(
                    onClick = { if (id == null) ulozit { vyber.launch(arrayOf("*/*")) } else vyber.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (s?.cert_alias == null) "Nahrát certifikát (.p12)" else "Nahrát jiný certifikát") }

                OutlinedButton(
                    onClick = {
                        val subjektId = id ?: return@OutlinedButton
                        pracuji = true
                        scope.launch {
                            overeni = vm.overit(subjektId)
                            pracuji = false
                        }
                    },
                    enabled = s?.cert_alias != null && !pracuji,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (pracuji) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Otestovat nastavení")
                }
                overeni?.let { o ->
                    Upozorneni(
                        o.popis + o.varovani.joinToString("") { "\nVarování ${it.kod}: ${it.text}" },
                        if (o.uspech) Icons.Filled.CheckCircle else Icons.Filled.Error,
                        barva = if (o.uspech) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                    )
                }
                Text(
                    "Test pošle ověřovací zprávu – nic se neeviduje.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (s != null) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedButton(
                    onClick = { smazat = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (ukazka) "Smazat ukázku" else "Odstranit subjekt") }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (smazat && s != null) {
        AlertDialog(
            onDismissRequest = { smazat = false },
            title = { Text(if (ukazka) "Smazat ukázku?" else "Odstranit subjekt ${s.nazev}?") },
            text = {
                Text(
                    if (ukazka) {
                        "Smaže se ukázkový subjekt i jeho ukázkové tržby."
                    } else {
                        "Z telefonu se smaže subjekt, jeho certifikát a všechny jeho tržby. U Finanční správy " +
                            "odeslané tržby zůstanou. Pokud je potřebujete pro účetní, nejdřív je vyexportujte " +
                            "(Nastavení → Export pro účetní). Smazání nejde vrátit."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val err = vm.smazatSubjekt(s.id)
                        smazat = false
                        if (err == null) zavrit() else chyba = err
                    }
                }) { Text(if (ukazka) "Smazat" else "Odstranit", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { smazat = false }) { Text("Zpět") } },
        )
    }

    soubor?.let { uri ->
        AlertDialog(
            onDismissRequest = { soubor = null; heslo = "" },
            title = { Text("Heslo k certifikátu") },
            text = {
                OutlinedTextField(
                    heslo, { heslo = it }, label = { Text("Heslo") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val subjektId = id ?: return@TextButton
                    scope.launch {
                        vm.nahratCertifikat(subjektId, uri, heslo)
                            .onSuccess { chyba = null; info = "Certifikát nahrán." }
                            .onFailure { chyba = it.message }
                        soubor = null
                        heslo = ""
                    }
                }) { Text("Nahrát") }
            },
            dismissButton = { TextButton(onClick = { soubor = null; heslo = "" }) { Text("Zrušit") } },
        )
    }
}
