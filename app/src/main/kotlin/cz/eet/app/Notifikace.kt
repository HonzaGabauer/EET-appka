package cz.eet.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import cz.eet.app.ui.AppViewModel
import cz.eet.app.ui.MainActivity
import cz.eet.data.Pokladna

/**
 * Systémové notifikace, když appka není otevřená: tržby čekají přes 24 h (a přes 48 h),
 * Finanční správa tržbu odmítla, certifikát brzy vyprší. Upozorní jen na **nový** problém
 * (vyšší úroveň než minule) – kontrola běží každou hodinu a nesmí otravovat pořád dokola.
 */
class Notifikace(private val context: Context, private val pokladna: Pokladna, private val nastaveni: Nastaveni) {
    private val prefs = context.getSharedPreferences("notifikace", Context.MODE_PRIVATE)
    private val nm = NotificationManagerCompat.from(context)

    fun vytvoritKanal() {
        val kanal = NotificationChannel(KANAL, "Odesílání tržeb", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Neodeslané a odmítnuté tržby, vypršení certifikátu"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(kanal)
    }

    /** Jestli appka smí notifikace ukazovat (Android 13+ oprávnění, nebo je uživatel vypnul). */
    fun povoleno(): Boolean = nm.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /**
     * Zkontroluje frontu a certifikáty. [upozornit] = false (appka je otevřená a problémy ukazuje
     * sama): jen si zapamatuje současný stav jako známý a smaže staré notifikace.
     * Volat mimo hlavní vlákno (čte DB).
     */
    fun zkontrolovat(upozornit: Boolean = true) {
        if (!upozornit) nm.cancelAll()
        val f = pokladna.stavFronty()

        // 1) Tržby čekající přes 24 h / přes 48 h (typicky výpadek internetu a zavřená appka).
        val uroven = when {
            f.lhutaPrekrocena -> 2
            f.varovat -> 1
            else -> 0
        }
        if (uroven == 0) {
            nm.cancel(ID_FRONTA)
        } else if (upozornit && uroven > prefs.getInt("fronta", 0)) {
            if (uroven == 2) {
                ukazat(
                    ID_FRONTA, "Uplynula lhůta 48 hodin",
                    "Neodeslané tržby: ${f.cekajicich}. Připojte telefon k internetu a otevřete appku.",
                    Cil.POKLADNA,
                )
            } else {
                ukazat(
                    ID_FRONTA, "Tržby čekají na odeslání přes 24 hodin",
                    "Neodeslané tržby: ${f.cekajicich}. Lhůta je 48 hodin – připojte telefon k internetu.",
                    Cil.POKLADNA,
                )
            }
        }
        prefs.edit { putInt("fronta", uroven) }

        // 2) Tržby odmítnuté Finanční správou (CHYBA) – samy se neopraví.
        if (f.odmitnutych == 0L) {
            nm.cancel(ID_ODMITNUTE)
        } else if (upozornit && f.odmitnutych > prefs.getLong("odmitnute", 0)) {
            ukazat(
                ID_ODMITNUTE, "Finanční správa odmítla tržbu",
                "Odmítnuté tržby: ${f.odmitnutych}. Otevřete přehled tržeb, opravte nastavení a odešlete je znovu.",
                Cil.TRZBY, den = f.odmitnutaOd?.toString(),
            )
        }
        prefs.edit { putLong("odmitnute", f.odmitnutych) }

        // 3) Certifikáty: 30 dní, 7 dní a vypršení. Nový certifikát (jiný alias) začíná znovu.
        pokladna.subjekty().forEach { s ->
            val dnu = AppViewModel.dnuDoKonce(s.cert_platnost_do)
            val prah = when {
                s.cert_alias == null || dnu == null -> 0
                dnu < 0 -> 3
                dnu <= 7 -> 2
                dnu <= 30 -> 1
                else -> 0
            }
            val klic = "cert_${s.id}"
            val minule = prefs.getString(klic, null)?.split(':')
            val minulyPrah = if (minule?.getOrNull(0) == s.cert_alias) minule?.getOrNull(1)?.toIntOrNull() ?: 0 else 0
            if (upozornit && prah > minulyPrah) {
                if (prah == 3) {
                    ukazat(
                        ID_CERT + s.id.toInt(), "Certifikát EET vypršel",
                        "${s.nazev}: tržby se neodešlou, dokud nenahrajete nový certifikát (zdarma v DIS+).",
                        Cil.SUBJEKT, subjekt = s.id,
                    )
                } else {
                    ukazat(
                        ID_CERT + s.id.toInt(), "Certifikát EET brzy vyprší",
                        "${s.nazev}: certifikát platí ještě $dnu dní. Nový získáte zdarma v DIS+.",
                        Cil.SUBJEKT, subjekt = s.id,
                    )
                }
            }
            prefs.edit { putString(klic, "${s.cert_alias}:$prah") }
        }

        // 4) Denní záloha na Google Drive dlouho neprošla (odhlášený účet, odebraný souhlas…).
        val z = nastaveni.stavZalohy.value
        val stara = nastaveni.denniZaloha.value &&
            (z.posledniMs == null || System.currentTimeMillis() - z.posledniMs > ZALOHA_STARA_MS)
        if (!stara) {
            nm.cancel(ID_ZALOHA)
        } else if (upozornit && !prefs.getBoolean("zaloha", false)) {
            ukazat(
                ID_ZALOHA, "Záloha na Google Drive nefunguje",
                "Poslední úspěšná záloha je starší než 3 dny." + (z.chyba?.let { " $it" } ?: ""),
                Cil.NASTAVENI,
            )
        }
        prefs.edit { putBoolean("zaloha", stara) }
    }

    private fun ukazat(id: Int, nadpis: String, text: String, cil: Cil, den: String? = null, subjekt: Long? = null) {
        if (!povoleno()) return
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CIL, cil.name)
            den?.let { putExtra(EXTRA_DEN, it) }
            subjekt?.let { putExtra(EXTRA_SUBJEKT, it) }
        }
        val pi = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, KANAL)
            .setSmallIcon(R.drawable.ic_notifikace)
            .setContentTitle(nadpis)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(id, n)
        } catch (_: SecurityException) {
            // Oprávnění odebrané mezi kontrolou a odesláním – upozornění zůstane v appce.
        }
    }

    enum class Cil { POKLADNA, TRZBY, SUBJEKT, NASTAVENI }

    companion object {
        const val KANAL = "eet-upozorneni"
        const val EXTRA_CIL = "cz.eet.app.cil"
        const val EXTRA_DEN = "cz.eet.app.den"
        const val EXTRA_SUBJEKT = "cz.eet.app.subjekt"
        private const val ID_FRONTA = 1
        private const val ID_ODMITNUTE = 2
        private const val ID_ZALOHA = 3
        private const val ID_CERT = 100
        private const val ZALOHA_STARA_MS = 3L * 24 * 60 * 60 * 1000
    }
}
