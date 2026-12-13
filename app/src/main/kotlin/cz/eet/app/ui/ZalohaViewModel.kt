package cz.eet.app.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.eet.app.GoogleAutorizace
import cz.eet.app.ZalohaWorker
import cz.eet.app.graph
import cz.eet.app.popisSitoveChyby
import cz.eet.core.EetCertificateException
import cz.eet.data.CsvExport
import cz.eet.data.DopadObnovy
import cz.eet.data.DriveAutorizaceException
import cz.eet.data.DriveSoubor
import cz.eet.data.ZalohaException
import cz.eet.data.ZalohaObsah
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate

/** Export CSV, záloha a obnova (soubor i Google Drive). */
class ZalohaViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph

    val denniZaloha = g.nastaveni.denniZaloha
    val stavZalohy = g.nastaveni.stavZalohy

    private val _maHeslo = MutableStateFlow(g.zaloha.maHeslo())
    val maHeslo: StateFlow<Boolean> = _maHeslo.asStateFlow()

    private val _maPojistku = MutableStateFlow(g.zaloha.maPojistku())
    /** V telefonu je pojistka dat z doby před poslední obnovou. */
    val maPojistku: StateFlow<Boolean> = _maPojistku.asStateFlow()

    private val _pracuji = MutableStateFlow<String?>(null)
    /** Popis probíhající operace (null = nic neběží). */
    val pracuji: StateFlow<String?> = _pracuji.asStateFlow()

    private val _hlaska = MutableStateFlow<String?>(null)
    val hlaska: StateFlow<String?> = _hlaska.asStateFlow()
    fun hlaskaZobrazena() { _hlaska.value = null }

    /** Souhlas s přístupem ke Google Drive, který má UI spustit. */
    private val _souhlas = MutableStateFlow<PendingIntent?>(null)
    val souhlas: StateFlow<PendingIntent?> = _souhlas.asStateFlow()
    private var poSouhlasu: (suspend () -> Unit)? = null

    sealed class Obnova {
        /** Zálohy na Google Drive – uživatel vybere, kterou obnovit. */
        class VyberDrive(val zalohy: List<DriveSoubor>) : Obnova()
        /** Záloha stažená/načtená, čeká se na heslo. */
        class Heslo(val data: ByteArray, val chyba: String? = null) : Obnova()
        /** Rozšifrováno, čeká se na potvrzení přepsání dat; [dopad] = co obnova v telefonu smaže. */
        class Potvrdit(val obsah: ZalohaObsah, val heslo: CharArray, val dopad: DopadObnovy) : Obnova()
    }

    private val _obnova = MutableStateFlow<Obnova?>(null)
    val obnova: StateFlow<Obnova?> = _obnova.asStateFlow()
    fun zrusitObnovu() { _obnova.value = null }

    // --- export ----------------------------------------------------------------------------

    /** Vytvoří CSV v cache a vrátí Intent pro sdílení (null + hláška, když nejsou tržby). */
    suspend fun exportCsv(subjektId: Long, od: LocalDate, do_: LocalDate): Intent? = withContext(Dispatchers.IO) {
        val s = g.pokladna.subjekt(subjektId) ?: return@withContext null
        val trzby = g.pokladna.zaObdobi(subjektId, od, do_)
        if (trzby.isEmpty()) {
            _hlaska.value = "V zvoleném období nejsou žádné tržby."
            return@withContext null
        }
        val dir = File(getApplication<Application>().cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, CsvExport.nazevSouboru(s, od, do_))
        f.writeText(CsvExport.csv(trzby), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(getApplication(), "${getApplication<Application>().packageName}.soubory", f)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Tržby ${s.nazev} ${Format.datum(od)} – ${Format.datum(do_)}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    // --- heslo a soubor ----------------------------------------------------------------------

    fun nastavitHeslo(heslo: String, znovu: String): String? {
        if (heslo != znovu) return "Hesla se neshodují."
        return try {
            g.zaloha.nastavitHeslo(heslo.toCharArray())
            _maHeslo.value = true
            _hlaska.value = "Heslo zálohy uloženo. Bez něj zálohu obnovit nepůjde – poznamenejte si ho."
            null
        } catch (e: ZalohaException) {
            e.message
        }
    }

    fun ulozitDoSouboru(uri: Uri) = prace("Vytvářím zálohu…") {
        val v = g.zaloha.vytvorit()
        getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(v.data) }
            ?: throw IOException("Soubor nejde zapsat.")
        _hlaska.value = "Záloha uložena do souboru." + (v.upozorneni?.let { " Pozor: $it" } ?: "")
    }

    fun nacistZeSouboru(uri: Uri) = prace("Načítám zálohu…") {
        val data = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Soubor nejde otevřít.")
        _obnova.value = Obnova.Heslo(data)
    }

    // --- obnova ----------------------------------------------------------------------------

    fun rozsifrovat(heslo: String) {
        val o = _obnova.value as? Obnova.Heslo ?: return
        prace("Ověřuji heslo…") {
            try {
                val obsah = g.zaloha.rozsifrovat(o.data, heslo.toCharArray())
                _obnova.value = Obnova.Potvrdit(obsah, heslo.toCharArray(), g.zaloha.dopad(obsah))
            } catch (e: ZalohaException) {
                _obnova.value = Obnova.Heslo(o.data, e.message)
            }
        }
    }

    fun potvrditObnovu() {
        val o = _obnova.value as? Obnova.Potvrdit ?: return
        _obnova.value = null
        prace("Obnovuji data…") {
            val novaRada = try {
                g.zaloha.obnovit(o.obsah, o.heslo)
            } finally {
                o.heslo.fill(' ')
                _maPojistku.value = g.zaloha.maPojistku()
            }
            _maHeslo.value = true
            g.planovac.naplanovat()
            _hlaska.value = "Obnoveno: " + Format.pocet(o.obsah.pocetSubjektu, "subjekt", "subjekty", "subjektů") +
                ", " + Format.pocet(o.obsah.pocetTrzeb, "tržba", "tržby", "tržeb") + "." +
                (novaRada?.let {
                    " Pořadová čísla pokračují novou řadou ($it…), aby se neopakovala čísla, " +
                        "která mezitím mohla odejít do EET z jiného zařízení."
                } ?: "") +
                (o.dopad.bezCertifikatu.takeIf { it.isNotEmpty() }?.let { " Nahrajte znovu certifikát: ${it.joinToString()}." } ?: "")
        }
    }

    // --- Google Drive ------------------------------------------------------------------------

    fun zalohovatNaDrive() = sGooglem("Zálohuji na Google Drive…") {
        val v = g.zaloha.naDrive()
        _hlaska.value = "Záloha nahrána na Google Drive." + (v.upozorneni?.let { " Pozor: $it" } ?: "")
    }

    /**
     * Obnoví pojistku – data z doby před poslední obnovou (zašifrovaná heslem obnovené zálohy).
     * I ona se slučuje: nastavení subjektů se vrátí, tržby z obou zůstanou.
     */
    fun obnovitPojistku() = prace("Načítám pojistku…") {
        val data = g.zaloha.pojistka() ?: throw ZalohaException("Pojistka v telefonu není.")
        _obnova.value = Obnova.Heslo(data)
    }

    fun obnovitZDrive() = sGooglem("Hledám zálohy na Google Drive…") {
        val zalohy = g.zaloha.zalohyNaDrive()
        if (zalohy.isEmpty()) {
            _hlaska.value = "Na Google Drive pro tento účet žádná záloha není."
        } else {
            _obnova.value = Obnova.VyberDrive(zalohy)
        }
    }

    /** Stáhne vybranou zálohu z Drive a zeptá se na heslo. */
    fun stahnoutZDrive(f: DriveSoubor) = sGooglem("Stahuji zálohu z Google Drive…") {
        _obnova.value = Obnova.Heslo(g.zaloha.stahnoutZDrive(f))
    }

    fun jeTotoZarizeni(f: DriveSoubor): Boolean = g.zaloha.jeTotoZarizeni(f)

    fun nastavitDenniZalohu(zapnuto: Boolean) {
        if (!zapnuto) {
            g.nastaveni.nastavitDenniZalohu(false)
            ZalohaWorker.nastavit(getApplication(), false)
            return
        }
        sGooglem("Zálohuji na Google Drive…") {
            g.zaloha.naDrive()
            g.nastaveni.nastavitDenniZalohu(true)
            ZalohaWorker.nastavit(getApplication(), true)
            _hlaska.value = "Denní záloha zapnuta, první záloha je na Google Drive."
        }
    }

    /** Výsledek obrazovky souhlasu Google. */
    fun souhlasVysledek(data: Intent?) {
        _souhlas.value = null
        val akce = poSouhlasu ?: return
        poSouhlasu = null
        prace("Zálohuji…") {
            when (GoogleAutorizace.zIntentu(getApplication(), data)) {
                is GoogleAutorizace.Stav.Token -> akce()
                is GoogleAutorizace.Stav.PotrebaSouhlas -> _hlaska.value = "Přístup ke Google Drive nebyl povolen."
            }
        }
    }

    fun souhlasZrusen() {
        _souhlas.value = null
        poSouhlasu = null
        _hlaska.value = "Přístup ke Google Drive nebyl povolen."
    }

    /** Spustí [akce] s přístupem ke Drive; když chybí souhlas, nechá UI ukázat obrazovku Googlu. */
    private fun sGooglem(popis: String, akce: suspend () -> Unit) = prace(popis) {
        when (val s = GoogleAutorizace.autorizovat(getApplication())) {
            is GoogleAutorizace.Stav.Token -> akce()
            is GoogleAutorizace.Stav.PotrebaSouhlas -> {
                poSouhlasu = akce
                _souhlas.value = s.intent
            }
        }
    }

    private fun prace(popis: String, blok: suspend () -> Unit) {
        if (_pracuji.value != null) return
        _pracuji.value = popis
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { blok() }
            } catch (e: DriveAutorizaceException) {
                _hlaska.value = e.message
            } catch (e: ZalohaException) {
                _hlaska.value = e.message
            } catch (e: EetCertificateException) {
                _hlaska.value = "Certifikát ze zálohy nejde otevřít: ${e.message}"
            } catch (e: IOException) {
                _hlaska.value = popisSitoveChyby(e) ?: "Chyba: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _pracuji.value = null
            }
        }
    }
}
