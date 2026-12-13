package cz.eet.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.cash.sqldelight.db.SqlDriver
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import cz.eet.data.DopadObnovy
import cz.eet.data.DriveAutorizaceException
import cz.eet.data.DriveSoubor
import cz.eet.data.DriveZaloha
import cz.eet.data.ZalohaDb
import cz.eet.data.dalsiPoradCis
import cz.eet.data.ZalohaException
import cz.eet.data.ZalohaFormat
import cz.eet.data.ZalohaObsah
import cz.eet.data.db.EetDatabase
import io.ktor.client.HttpClient
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Hláška, když se nejde spojit s Googlem (režim letadlo, bez signálu). */
const val BEZ_INTERNETU = "Telefon není připojený k internetu, Google Drive teď nejde použít. Zkuste to, až bude připojení."

/**
 * Srozumitelný popis síťové chyby (místo „Unable to resolve host…“), nebo null, když nejde o síť
 * (např. chyba zápisu souboru).
 */
fun popisSitoveChyby(e: IOException): String? = when {
    e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.NoRouteToHostException -> BEZ_INTERNETU
    e is java.net.SocketTimeoutException || e.javaClass.simpleName.contains("Timeout") ->
        "Google Drive neodpovídá – pomalé nebo přerušené připojení. Zkuste to znovu."
    e is javax.net.ssl.SSLException || e is java.net.SocketException -> "Spojení s Google Drive se přerušilo. Zkuste to znovu."
    else -> null
}

/** Přístup ke Google Drive (scope drive.appdata) přes Google Identity AuthorizationClient. */
object GoogleAutorizace {
    private val pozadavek = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(DriveZaloha.SCOPE)))
        .build()

    /** Výsledek žádosti: buď token, nebo [PendingIntent] se souhlasem, který musí ukázat UI. */
    sealed class Stav {
        data class Token(val token: String) : Stav()
        data class PotrebaSouhlas(val intent: PendingIntent) : Stav()
    }

    suspend fun autorizovat(context: Context): Stav {
        val r = Identity.getAuthorizationClient(context).authorize(pozadavek).await()
        return vyhodnotit(r)
    }

    fun zIntentu(context: Context, data: Intent?): Stav =
        vyhodnotit(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))

    /** Token bez UI (pro práci na pozadí); když je třeba souhlas, vyhodí [DriveAutorizaceException]. */
    suspend fun token(context: Context): String = when (val s = autorizovat(context)) {
        is Stav.Token -> s.token
        is Stav.PotrebaSouhlas -> throw DriveAutorizaceException("Povolte appce znovu přístup ke Google Drive (Nastavení → Záloha).")
    }

    private fun vyhodnotit(r: AuthorizationResult): Stav {
        val pi = r.pendingIntent
        if (r.hasResolution() && pi != null) return Stav.PotrebaSouhlas(pi)
        return Stav.Token(r.accessToken ?: throw DriveAutorizaceException("Google nevrátil přístupový token."))
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { k ->
        addOnSuccessListener { k.resume(it) }
        addOnFailureListener { e ->
            val bezSite = (e as? com.google.android.gms.common.api.ApiException)?.statusCode ==
                com.google.android.gms.common.api.CommonStatusCodes.NETWORK_ERROR
            k.resumeWithException(
                ZalohaException(
                    if (bezSite) {
                        BEZ_INTERNETU
                    } else {
                        "Přihlášení ke Googlu selhalo: ${e.message ?: e.javaClass.simpleName}. " +
                            "Je v telefonu účet Google a appka zaregistrovaná v Google Cloud (viz README)?"
                    },
                    e,
                ),
            )
        }
        addOnCanceledListener { k.cancel() }
    }
}

/**
 * Vytvoření a obnova šifrované zálohy (databáze + certifikáty). Heslo zálohy se v telefonu drží
 * zašifrované [Trezor]em, aby šla denní záloha udělat bez uživatele.
 */
class ZalohaSluzba(
    private val context: Context,
    private val db: EetDatabase,
    driver: SqlDriver,
    private val certifikaty: CertStore,
    private val nastaveni: Nastaveni,
    http: HttpClient,
) {
    private val zalohaDb = ZalohaDb(db, driver)
    private val hesloSoubor = File(context.filesDir, "zaloha-heslo.bin")
    private val drive = DriveZaloha(http) { GoogleAutorizace.token(context) }
    private val pojistkaSoubor = File(context.filesDir, "zaloha-pred-obnovou.bin")

    /** Vytvoření a obnova zálohy neběží souběžně (denní záloha × ruční obnova). */
    private val zamek = Any()

    fun maHeslo(): Boolean = hesloSoubor.exists()

    fun nastavitHeslo(heslo: CharArray) {
        if (heslo.size < ZalohaFormat.MIN_DELKA_HESLA) throw ZalohaException("Heslo zálohy musí mít aspoň ${ZalohaFormat.MIN_DELKA_HESLA} znaků.")
        val b = String(heslo).toByteArray(Charsets.UTF_8)
        hesloSoubor.writeBytes(Trezor.zasifrovat(b))
        b.fill(0)
    }

    private fun heslo(): CharArray {
        if (!hesloSoubor.exists()) throw ZalohaException("Nejdřív nastavte heslo zálohy.")
        val b = try {
            Trezor.rozsifrovat(hesloSoubor.readBytes())
        } catch (e: Exception) {
            throw ZalohaException("Uložené heslo zálohy nejde přečíst – nastavte ho znovu.", e)
        }
        return String(b, Charsets.UTF_8).toCharArray().also { b.fill(0) }
    }

    /** Vytvořená záloha; [chybiCertifikat] = subjekty, jejichž certifikát se nepodařilo přidat. */
    class Vytvorena(val data: ByteArray, val chybiCertifikat: List<String>) {
        /** Upozornění pro uživatele, když záloha není úplná (null = je úplná). */
        val upozorneni: String?
            get() = chybiCertifikat.takeIf { it.isNotEmpty() }?.let {
                "Záloha neobsahuje certifikát: ${it.joinToString()}. Nahrajte ho u subjektu znovu."
            }
    }

    /** Zašifrovaná záloha uloženým heslem. Blokující – volat mimo hlavní vlákno. */
    fun vytvorit(): Vytvorena = synchronized(zamek) { vytvorit(heslo()) }

    private fun vytvorit(h: CharArray): Vytvorena {
        val tabulky = zalohaDb.export()
        val subjekty = db.subjektQueries.vsechny().executeAsList()
        val certy = subjekty.mapNotNull { it.cert_alias }.distinct().mapNotNull { certifikaty.exportovat(it) }
        val mame = certy.map { it.alias }.toSet()
        val chybi = subjekty.filter { it.cert_alias != null && it.cert_alias !in mame }.map { it.nazev }
        val obsah = ZalohaObsah(EetDatabase.Schema.version, Instant.now(), tabulky, certy)
        try {
            return Vytvorena(ZalohaFormat.zasifrovat(obsah, h), chybi)
        } finally {
            h.fill(' ')
            certy.forEach { it.heslo.fill(' ') }
        }
    }

    fun rozsifrovat(data: ByteArray, heslo: CharArray): ZalohaObsah = ZalohaFormat.rozsifrovat(data, heslo)

    /** Co obnova změní (tržby jen v telefonu, chybějící certifikáty) – pro potvrzovací dialog. */
    fun dopad(obsah: ZalohaObsah): DopadObnovy = zalohaDb.dopad(obsah)

    /** Pojistka z poslední obnovy: data, která v telefonu byla před ní (zašifrovaná heslem obnovené zálohy). */
    fun pojistka(): ByteArray? = pojistkaSoubor.takeIf { it.exists() }?.readBytes()

    fun maPojistku(): Boolean = pojistkaSoubor.exists()

    /**
     * Obnoví zálohu a sloučí s ní data z telefonu (nic z telefonu se neztratí). Heslo, kterým šla otevřít, se uloží jako heslo dalších záloh.
     * Vrací pořadové číslo, kterým pokračují subjekty s novou řadou (null = řady pokračují).
     *
     * Celá záloha se nejdřív ověří. Před změnou se současná data uloží do pojistky (stejné heslo);
     * databáze a certifikáty se mění tak, aby při chybě zůstalo všechno beze změny
     * (viz [ZalohaDb.obnovitVse]). Souběžná automatická záloha počká.
     */
    fun obnovit(obsah: ZalohaObsah, heslo: CharArray): String? = synchronized(zamek) {
        zalohaDb.zkontrolovat(obsah)
        if (db.subjektQueries.vsechny().executeAsList().isNotEmpty()) {
            val pojistka = vytvorit(heslo.copyOf()).data
            val docasny = File(context.filesDir, "zaloha-pred-obnovou.tmp")
            docasny.writeBytes(pojistka)
            if (!docasny.renameTo(pojistkaSoubor)) throw ZalohaException("Nepodařilo se uložit pojistku současných dat. Nic se nezměnilo.")
        }
        val noveRady = zalohaDb.obnovitVse(obsah, certifikaty)
        nastavitHeslo(heslo)
        val subjekty = db.subjektQueries.vsechny().executeAsList()
        if (subjekty.none { it.id == nastaveni.vybranySubjekt.value }) nastaveni.vybratSubjekt(subjekty.firstOrNull()?.id)
        if (noveRady.isEmpty()) return null
        return subjekty.firstOrNull { it.nazev in noveRady }?.dalsiPoradCis
    }

    suspend fun naDrive(): Vytvorena {
        val v = vytvorit()
        val f = drive.nahrat(v.data, "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(), nastaveni.idZarizeni)
        nastaveni.zalohovano(f.zmeneno ?: Instant.now(), v.upozorneni)
        return v
    }

    /** Zálohy na Drive (všechna zařízení na účtu), nejnovější napřed. */
    suspend fun zalohyNaDrive(): List<DriveSoubor> = drive.seznam()

    /** Záloha nahraná tímto zařízením (podle id instalace). */
    fun jeTotoZarizeni(f: DriveSoubor): Boolean = f.idZarizeni == nastaveni.idZarizeni

    suspend fun stahnoutZDrive(f: DriveSoubor): ByteArray = drive.stahnout(f)
}

/** Denní záloha na Google Drive (jen se sítí). */
class ZalohaWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (!g.nastaveni.denniZaloha.value || !g.zaloha.maHeslo()) return Result.success()
        return try {
            g.zaloha.naDrive()
            Result.success()
        } catch (e: IOException) {
            if (runAttemptCount < 3) Result.retry() else chyba(g, popisSitoveChyby(e) ?: "Síťová chyba: ${e.message}")
        } catch (e: DriveAutorizaceException) {
            chyba(g, e.message)
        } catch (e: ZalohaException) {
            chyba(g, e.message)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            chyba(g, "Záloha selhala: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Chyba se zapíše a worker skončí úspěchem – další pokus je zítra (opakovat hned nemá smysl
     * u chyb, které musí vyřešit uživatel). Když záloha dlouho neprojde, upozorní [Notifikace].
     */
    private fun chyba(g: AppGraph, text: String?): Result {
        g.nastaveni.zalohovano(null, text ?: "Záloha selhala.")
        return Result.success()
    }

    companion object {
        private const val NAZEV = "eet-zaloha-denne"

        fun nastavit(context: Context, zapnuto: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!zapnuto) {
                wm.cancelUniqueWork(NAZEV)
                return
            }
            wm.enqueueUniquePeriodicWork(
                NAZEV,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ZalohaWorker>(24, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }
    }
}
