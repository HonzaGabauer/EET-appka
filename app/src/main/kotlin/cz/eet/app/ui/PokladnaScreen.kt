package cz.eet.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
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
import cz.eet.data.CastDph
import cz.eet.data.Dph
import cz.eet.data.Spayd
import cz.eet.data.StavFronty
import cz.eet.data.ZpusobPlatby
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.OutlinedButton
import cz.eet.data.jeUkazka
import cz.eet.data.bereKarty
import cz.eet.data.dalsiPoradCis
import cz.eet.data.platceDph
import cz.eet.data.sazbyDph
import cz.eet.data.db.Subjekt
import java.time.LocalDate

private val ZPUSOBY = listOf(ZpusobPlatby.HOTOVE to "Hotově", ZpusobPlatby.KARTA to "Karta", ZpusobPlatby.QR to "QR")

@Composable
fun PokladnaScreen(vm: AppViewModel, modifier: Modifier, otevritSubjekt: (Long?) -> Unit, otevritTrzby: (LocalDate) -> Unit) {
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
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = vm::zalozitUkazku) { Text("Vyzkoušet bez certifikátu") }
            Spacer(Modifier.height(4.dp))
            Text(
                "Ukázkové tržby se nikam neposílají. Ukázku pak smažete v Nastavení.",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    // DPH: plátce s více sazbami může účet rozepsat (např. jídlo 12 % + alkohol 21 %).
    // Do EET jde jen celková částka; rozpis se uloží pro účetní.
    val sazby = s.sazbyDph
    val vicSazeb = s.platceDph && sazby.size > 1
    var zvolenaSazba by rememberSaveable(s.id) { mutableIntStateOf(sazby.first()) }
    val sazba = zvolenaSazba.takeIf { it in sazby } ?: sazby.first()
    var rozpisText by rememberSaveable(s.id) { mutableStateOf("") }
    val rozpis = if (vicSazeb) Dph.rozpis(rozpisText) else emptyList()
    val casti = rozpis + listOfNotNull(vstup.halere?.takeIf { it > 0 }?.let { CastDph(sazba, it) })
    val celkem = if (vicSazeb) casti.sumOf { it.castka } else vstup.halere ?: 0

    // Subjekt bez platebního terminálu: „Karta“ se nenabízí (zvolená karta z jiného subjektu → hotově).
    val zpusoby = if (s.bereKarty) ZPUSOBY else ZPUSOBY.filter { it.first != ZpusobPlatby.KARTA }
    val zpusobTed = zpusob.takeIf { z -> zpusoby.any { it.first == z } } ?: ZpusobPlatby.HOTOVE

    fun evidovat(ocekavanePoradCis: String? = null) {
        if (celkem <= 0) return
        // Částka se smaže až po uložení tržby – když se uložit nepodaří, zůstane na displeji.
        vm.evidovat(celkem, zpusobTed, if (vicSazeb) casti else emptyList(), s.id, ocekavanePoradCis) {
            text = ""
            rozpisText = ""
        }
    }

    fun pridatDoRozpisu() {
        val h = vstup.halere?.takeIf { it > 0 } ?: return
        rozpisText = Dph.rozpisText(rozpis + CastDph(sazba, h)).orEmpty()
        text = ""
    }

    // Výška klávesnice podle obrazovky: nad klávesnicí má zbýt ~210 dp na plnou kartu výsledku.
    // Když ani se 40dp klávesami nezbude, přepne se obrazovka do kompaktní podoby (malý telefon).
    // Upozornění podle závažnosti; na pokladně je místo jen pro jedno (zbytek po vyřešení).
    val hlaseni = hlaseniPokladny(s, fronta, otevritSubjekt, otevritTrzby)

    BoxWithConstraints(modifier.fillMaxSize()) {
    // subjekt, řádky pod klávesnicí, tlačítko, mezery (+ pruh s upozorněním, ~2 řádky)
    // Na malém displeji je pruh jednořádkový s krátkým textem, aby zbylo místo na částku.
    val malyDisplej = maxHeight < 560.dp
    val pruh = when {
        hlaseni.isEmpty() -> 0.dp
        malyDisplej -> 44.dp
        else -> 84.dp
    }
    val ostatni = (if (vicSazeb) 290.dp else 222.dp) + pruh
    // S pruhem na malém displeji smí být klávesy nižší, jinak by nezbylo místo na částku.
    val klavesa = ((maxHeight - ostatni - 210.dp) / 4).coerceIn(if (malyDisplej && pruh > 0.dp) 32.dp else 40.dp, 60.dp)
    val kompakt = maxHeight - ostatni - klavesa * 4 < 210.dp
    val mezera = if (kompakt) 6.dp else 12.dp
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        VyberSubjektu(subjekty.map { it.id to it.nazev }, s.id, s.nazev, vm::vybratSubjekt)
        hlaseni.firstOrNull()?.let { h ->
            val dalsi = if (hlaseni.size > 1) " (+${hlaseni.size - 1} další)" else ""
            Upozorneni(
                (if (malyDisplej) h.kratce else h.text) + dalsi,
                if (h.chyba) Icons.Filled.Error else Icons.Filled.Warning,
                barva = if (h.chyba) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                onClick = h.akce,
                jedenRadek = malyDisplej,
            )
        } ?: if (fronta.cekajicich > 0) {
            Text(
                "Čeká na odeslání: ${fronta.cekajicich}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        } else Unit

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val v = vysledek
            if (v != null && text.isEmpty() && rozpis.isEmpty()) {
                VysledekKarta(v, kompakt, vm::zavritVysledek)
            } else {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    if (rozpis.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                rozpis.joinToString("  +  ") { "${Format.kc(it.castka)} (${it.sazba} %)" },
                                style = if (kompakt) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.End,
                                maxLines = if (kompakt) 1 else 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { rozpisText = "" }, modifier = Modifier.size(if (kompakt) 28.dp else 48.dp)) {
                                Icon(Icons.Filled.Close, "Zrušit rozpis")
                            }
                        }
                    }
                    Text(
                        vstup.zobrazeni + " Kč",
                        fontSize = when {
                            rozpis.isEmpty() -> if (kompakt) 48.sp else 56.sp
                            kompakt -> 32.sp
                            else -> 44.sp
                        },
                        fontWeight = FontWeight.Light,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // Na malé obrazovce ukazuje celkovou částku tlačítko „Evidovat …“.
                    if (rozpis.isNotEmpty() && !kompakt) {
                        Text("Celkem ${Format.kc(celkem)}", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }

        Klavesnice(
            vyska = klavesa,
            mezera = if (kompakt) 6.dp else 8.dp,
            stisk = { text = vstup.stisk(it).text; if (vysledek != null) vm.zavritVysledek() },
            smazat = { text = vstup.smazat().text },
            vymazat = { text = "" },
        )
        if (vicSazeb) {
            Spacer(Modifier.height(if (kompakt) 6.dp else 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    sazby.forEachIndexed { i, x ->
                        SegmentedButton(
                            selected = sazba == x,
                            onClick = { zvolenaSazba = x },
                            shape = SegmentedButtonDefaults.itemShape(i, sazby.size),
                        ) { Text("$x %") }
                    }
                }
                Spacer(Modifier.size(8.dp))
                FilledTonalButton(onClick = ::pridatDoRozpisu, enabled = (vstup.halere ?: 0) > 0) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                    Text("Přidat")
                }
            }
        }
        Spacer(Modifier.height(if (kompakt) 6.dp else if (vicSazeb) 8.dp else 12.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            zpusoby.forEachIndexed { i, (z, popis) ->
                SegmentedButton(
                    selected = zpusobTed == z,
                    onClick = { zpusob = z },
                    shape = SegmentedButtonDefaults.itemShape(i, zpusoby.size),
                ) { Text(popis) }
            }
        }
        Spacer(Modifier.height(mezera))
        Button(
            onClick = { if (zpusobTed == ZpusobPlatby.QR) potvrditQr = true else evidovat() },
            enabled = celkem > 0 && !odesilani,
            modifier = Modifier.fillMaxWidth().height(if (kompakt) 48.dp else 56.dp),
        ) {
            if (odesilani) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Text(if (rozpis.isEmpty()) "Evidovat tržbu" else "Evidovat ${Format.kc(celkem)}", fontSize = 18.sp)
            }
        }
        Spacer(Modifier.height(mezera))
    }
    }

    if (potvrditQr) {
        val castka = celkem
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
            // Bez platného QR kódu nejde platbu potvrdit (zákazník neměl podle čeho platit).
            // Tržba dostane přesně to číslo, které je ve zprávě pro příjemce; jinak se neuloží.
            confirmButton = {
                TextButton(onClick = { potvrditQr = false; evidovat(poradCis) }, enabled = spayd != null && !odesilani) { Text("Zaplaceno") }
            },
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

private class Hlaseni(val text: String, val kratce: String, val chyba: Boolean, val akce: (() -> Unit)?)

/** Upozornění pro pokladnu, nejzávažnější první. */
private fun hlaseniPokladny(
    s: Subjekt,
    f: StavFronty,
    otevritSubjekt: (Long?) -> Unit,
    otevritTrzby: (LocalDate) -> Unit,
): List<Hlaseni> {
    val dnuCert = if (s.cert_alias != null) AppViewModel.dnuDoKonce(s.cert_platnost_do) else null
    if (s.jeUkazka) {
        // Fronta a odmítnuté tržby se týkají skutečných subjektů – ukázce nejdřív ukázat, co je zač.
        return listOf(
            Hlaseni("UKÁZKA – tržby se nikam neposílají. Pro skutečnou evidenci přidejte svůj subjekt.", "UKÁZKA – nic se neposílá", false) { otevritSubjekt(s.id) },
        ) + hlaseniPokladny(s.copy(ukazka = 0, cert_alias = "ukazka", cert_platnost_do = null), f, otevritSubjekt, otevritTrzby)
    }
    return listOfNotNull(
        Hlaseni("Certifikát vypršel – tržby se neodešlou. Nahrajte nový (zdarma v DIS+).", "Certifikát vypršel!", true) { otevritSubjekt(s.id) }
            .takeIf { dnuCert != null && dnuCert < 0 },
        // Odmítnuté tržby se samy neopraví – klepnutím na přehled tržeb toho dne.
        Hlaseni(
            "Finanční správa odmítla tržby: ${f.odmitnutych}. Klepněte, opravte a odešlete znovu.",
            "Odmítnuté tržby: ${f.odmitnutych}", true,
        ) {
            f.odmitnutaOd?.let(otevritTrzby)
        }.takeIf { f.odmitnutych > 0 },
        Hlaseni(
            "Neodeslané tržby: ${f.cekajicich}. Uplynula lhůta 48 hodin – zkontrolujte připojení.",
            "Neodeslané přes 48 h: ${f.cekajicich}", true, null,
        )
            .takeIf { f.lhutaPrekrocena },
        Hlaseni(
            "Neodeslané tržby: ${f.cekajicich}, nejstarší přes 24 hodin. Připojte telefon k internetu.",
            "Neodeslané přes 24 h: ${f.cekajicich}", true, null,
        )
            .takeIf { f.varovat && !f.lhutaPrekrocena },
        Hlaseni("Subjekt nemá certifikát – tržby se uloží, ale neodešlou.", "Chybí certifikát", false) { otevritSubjekt(s.id) }
            .takeIf { s.cert_alias == null },
        Hlaseni("Certifikát vyprší za $dnuCert dní. Nový získáte zdarma v DIS+.", "Certifikát vyprší za $dnuCert dní", false) { otevritSubjekt(s.id) }
            .takeIf { dnuCert != null && dnuCert in 0..30 },
    )
}

@Composable
fun Upozorneni(
    text: String,
    ikona: androidx.compose.ui.graphics.vector.ImageVector,
    barva: Color = MaterialTheme.colorScheme.secondaryContainer,
    onClick: (() -> Unit)? = null,
    jedenRadek: Boolean = false,
) {
    Surface(
        color = barva,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        onClick = onClick ?: {},
        enabled = onClick != null,
    ) {
        Row(Modifier.padding(if (jedenRadek) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ikona, null, modifier = if (jedenRadek) Modifier.size(20.dp) else Modifier)
            Spacer(Modifier.size(12.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (jedenRadek) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VysledekKarta(v: VysledekEvidence, kompakt: Boolean, zavrit: () -> Unit) {
    val (barva, ikona, nadpis, popis) = when (v) {
        is VysledekEvidence.Odeslano -> Ctverice(
            barvaOdeslano(), Icons.Filled.CheckCircle, "Odesláno",
            "POK ${v.pok}" + if (v.test) "\nTestovací prostředí – není platné potvrzení!" else "",
        )
        is VysledekEvidence.Ceka -> Ctverice(
            barvaCeka(), Icons.Filled.Schedule, "Uloženo, čeká na odeslání",
            listOfNotNull(kratkyDuvod(v.duvod), "Odešle se automaticky, jakmile bude EET dostupná.").joinToString("\n"),
        )
        is VysledekEvidence.Chyba -> Ctverice(
            MaterialTheme.colorScheme.error, Icons.Filled.Error, "Uloženo, EET tržbu odmítla",
            v.text + "\nOpravte nastavení a tržbu odešlete znovu z přehledu tržeb.",
        )
        is VysledekEvidence.Neulozeno -> Ctverice(MaterialTheme.colorScheme.error, Icons.Filled.Error, "Neuloženo", v.text)
        is VysledekEvidence.Ukazka -> Ctverice(
            MaterialTheme.colorScheme.onSurfaceVariant, Icons.Filled.Info, "Ukázka – neodesláno",
            "Ukázkový subjekt: tržba se uložila jen v telefonu, nikam se neposlala a nemá POK.",
        )
    }
    val poradCis = when (v) {
        is VysledekEvidence.Odeslano -> v.poradCis
        is VysledekEvidence.Ceka -> v.poradCis
        is VysledekEvidence.Ukazka -> v.poradCis
        is VysledekEvidence.Chyba -> v.poradCis
        is VysledekEvidence.Neulozeno -> null
    }
    Card(
        onClick = zavrit,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (kompakt) {
            // Malý telefon: vodorovně a nanejvýš tři řádky, ať se karta vejde nad klávesnici.
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(ikona, null, tint = barva, modifier = Modifier.size(32.dp))
                Spacer(Modifier.size(12.dp))
                Column {
                    Text("$nadpis · ${Format.kc(v.castka)}", style = MaterialTheme.typography.titleMedium, color = barva, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(poradCis?.let { "č. $it" }, popis.replace("\n", " · ")).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            return@Card
        }
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(ikona, null, tint = barva, modifier = Modifier.size(48.dp))
            Text(Format.kc(v.castka), style = MaterialTheme.typography.headlineMedium)
            Text(nadpis, style = MaterialTheme.typography.titleMedium, color = barva)
            if (v is VysledekEvidence.Odeslano) Text("č. ${v.poradCis}", style = MaterialTheme.typography.bodySmall)
            if (v is VysledekEvidence.Ceka) Text("č. ${v.poradCis}", style = MaterialTheme.typography.bodySmall)
            if (v is VysledekEvidence.Ukazka) Text("č. ${v.poradCis}", style = MaterialTheme.typography.bodySmall)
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
private fun Klavesnice(vyska: androidx.compose.ui.unit.Dp, mezera: androidx.compose.ui.unit.Dp, stisk: (Char) -> Unit, smazat: () -> Unit, vymazat: () -> Unit) {
    val radky = listOf("123", "456", "789", ",0<")
    Column(verticalArrangement = Arrangement.spacedBy(mezera)) {
        radky.forEach { radek ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                radek.forEach { c ->
                    val m = Modifier.weight(1f).height(vyska)
                    if (c == '<') {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = m.combinedClickable(onClick = smazat, onLongClick = vymazat),
                        ) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.AutoMirrored.Filled.Backspace, "Smazat") }
                        }
                    } else {
                        // Bez vnitřního okraje – i na nízké klávese (32 dp) se číslice vejde celá.
                        FilledTonalButton(onClick = { stisk(c) }, modifier = m, shape = MaterialTheme.shapes.medium, contentPadding = PaddingValues(0.dp)) {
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
