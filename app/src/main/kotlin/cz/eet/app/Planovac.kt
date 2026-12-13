package cz.eet.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import android.util.Log
import kotlinx.coroutines.CancellationException
import cz.eet.data.Pokladna
import java.util.concurrent.TimeUnit

/** Odesílání fronty na pozadí. Běží jen se sítí; přežije zavření appky i restart telefonu. */
class EetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        // Opakování řídí fronta sama (odstupy v DB, tržba zůstává CEKA, dokud nemá POK), proto
        // worker vždy končí úspěchem a další běh naplánuje podle nejbližšího pokusu. Neočekávaná
        // chyba (např. databáze) nesmí zastavit plánování ani upozornění.
        try {
            g.fronta.zpracovat()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("EetWorker", "Průchod frontou selhal", e)
        }
        runCatching { g.planovac.naplanovat(zWorkeru = true) }
        runCatching { g.notifikace.zkontrolovat() } // tržba z fronty mohla být odmítnuta
        return Result.success()
    }
}

/**
 * Hodinová kontrola bez podmínky sítě: právě bez internetu tržby čekají a hrozí lhůta 48 h,
 * takže upozornění nesmí záviset na spojení. Kontroluje i platnost certifikátů.
 */
class KontrolaWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.graph.notifikace.zkontrolovat()
        return Result.success()
    }
}

class Planovac(context: Context, private val pokladna: Pokladna) {
    private val wm = WorkManager.getInstance(context)
    private val sit = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Pojistka: projít frontu aspoň každých 15 minut (minimum WorkManageru). */
    fun zajistitPeriodickou() {
        wm.enqueueUniquePeriodicWork(
            "eet-fronta-periodicky",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<EetWorker>(15, TimeUnit.MINUTES).setConstraints(sit).build(),
        )
        wm.enqueueUniquePeriodicWork(
            "eet-kontrola",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<KontrolaWorker>(1, TimeUnit.HOURS).build(),
        )
    }

    /**
     * Naplánuje další průchod na okamžik nejbližšího pokusu. Volat mimo hlavní vlákno (čte DB).
     * Z workeru se nový běh připojí za běžící (jinak by se sám zrušil).
     */
    fun naplanovat(zWorkeru: Boolean = false) {
        val stav = pokladna.stavFronty()
        val pristi = stav.pristiPokusMs ?: return
        val delay = (pristi - System.currentTimeMillis()).coerceAtLeast(0)
        wm.enqueueUniqueWork(
            "eet-fronta",
            if (zWorkeru) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<EetWorker>()
                .setConstraints(sit)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build(),
        )
    }
}
