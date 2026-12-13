package cz.eet.app

import android.app.Application
import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import cz.eet.data.EetFronta
import cz.eet.data.KtorEetTransport
import cz.eet.data.Pokladna
import cz.eet.data.db.EetDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class EetApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.notifikace.vytvoritKanal()
        graph.planovac.zajistitPeriodickou()
        graph.scope.launch { graph.planovac.naplanovat() }
    }
}

val Context.graph: AppGraph get() = (applicationContext as EetApp).graph

/** Ruční „DI“: jedna instance všeho pro celou appku. */
class AppGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val driver = AndroidSqliteDriver(
        schema = EetDatabase.Schema,
        context = context,
        name = "eet.db",
        callback = object : AndroidSqliteDriver.Callback(EetDatabase.Schema) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                db.setForeignKeyConstraintsEnabled(true)
            }
        },
    )
    val db: EetDatabase = EetDatabase(driver)

    val pokladna = Pokladna(db)
    val certifikaty = CertStore(context)
    val nastaveni = Nastaveni(context)

    private val http = HttpClient(OkHttp) {
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            requestTimeoutMillis = 10_000
            socketTimeoutMillis = 10_000
        }
        expectSuccess = false
    }

    val fronta = EetFronta(db, KtorEetTransport(http), certifikaty)
    val planovac = Planovac(context, pokladna)
    val notifikace = Notifikace(context, pokladna, nastaveni)

    /** Drive API má delší přenosy než EET. */
    private val httpDrive = HttpClient(OkHttp) {
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 120_000
            socketTimeoutMillis = 60_000
        }
        expectSuccess = false
    }
    val zaloha = ZalohaSluzba(context, db, driver, certifikaty, nastaveni, httpDrive)
}
