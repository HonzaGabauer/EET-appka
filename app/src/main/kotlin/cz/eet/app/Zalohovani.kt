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
            k.resumeWithException(
                ZalohaException(
                    "Přihlášení ke Googlu selhalo: ${e.message ?: e.javaClass.simpleName}. " +
                        "Je v telefonu účet Google a appka zaregistrovaná v Google Cloud (viz README)?",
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

    /** Zašifrovaná záloha uloženým heslem. Blokující – volat mimo hlavní vlákno. */
    fun vytvorit(): ByteArray {
        val tabulky = zalohaDb.export()
        val aliasy = db.subjektQueries.vsechny().executeAsList().mapNotNull { it.cert_alias }.distinct()
        val certy = aliasy.mapNotNull { certifikaty.exportovat(it) }
        val obsah = ZalohaObsah(EetDatabase.Schema.version, Instant.now(), tabulky, certy)
        val h = heslo()
        try {
            return ZalohaFormat.zasifrovat(obsah, h)
        } finally {
            h.fill(' ')
            certy.forEach { it.heslo.fill(' ') }
        }
    }

    fun rozsifrovat(data: ByteArray, heslo: CharArray): ZalohaObsah = ZalohaFormat.rozsifrovat(data, heslo)

    /**
     * Nahradí všechna data zálohou. Heslo, kterým šla otevřít, se uloží jako heslo dalších záloh.
     * Vrací pořadové číslo, kterým pokračují subjekty s novou řadou (null = řady pokračují).
     */
    fun obnovit(obsah: ZalohaObsah, heslo: CharArray): String? {
        certifikaty.nahraditVse(obsah.certifikaty)
        val noveRady = zalohaDb.obnovit(obsah)
        nastavitHeslo(heslo)
        val subjekty = db.subjektQueries.vsechny().executeAsList()
        if (subjekty.none { it.id == nastaveni.vybranySubjekt.value }) nastaveni.vybratSubjekt(subjekty.firstOrNull()?.id)
        if (noveRady.isEmpty()) return null
        return subjekty.firstOrNull { it.nazev in noveRady }?.dalsiPoradCis
    }

    suspend fun naDrive(): DriveSoubor {
        val data = vytvorit()
        return drive.nahrat(data).also { nastaveni.zalohovano(it.zmeneno ?: Instant.now(), null) }
    }

    suspend fun najitNaDrive(): DriveSoubor? = drive.najit()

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
            if (runAttemptCount < 3) Result.retry() else chyba(g, "Síťová chyba: ${e.message}")
        } catch (e: DriveAutorizaceException) {
            chyba(g, e.message)
        } catch (e: ZalohaException) {
            chyba(g, e.message)
        }
    }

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
