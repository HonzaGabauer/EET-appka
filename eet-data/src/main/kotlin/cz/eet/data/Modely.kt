package cz.eet.data

import cz.eet.core.EetCredentials
import cz.eet.data.db.Subjekt

public enum class ZpusobPlatby { HOTOVE, KARTA, QR }

public enum class StavTrzby {
    /** Ve frontě – ještě nemá POK. */
    CEKA,

    /** Má POK. */
    ODESLANO,

    /** Trvalá chyba – musí ji vyřešit uživatel a dát „Odeslat znovu“. */
    CHYBA,
}

/** Certifikát subjektu z úložiště platformy (Android Keystore / Windows). */
public fun interface CertifikatProvider {
    /** @throws cz.eet.core.EetCertificateException certifikát chybí nebo nejde otevřít. */
    public fun certifikat(subjekt: Subjekt): EetCredentials
}

/** Stav fronty pro hlavní obrazovku (počítadlo čekajících a upozornění na lhůty). */
public data class StavFronty(
    val cekajicich: Long,
    /** Nejstarší čekající tržba (epoch ms) nebo null. */
    val nejstarsiMs: Long?,
    /** Nejstarší čeká déle než 24 h – appka varuje. */
    val varovat: Boolean,
    /** Nejstarší čeká déle než 48 h – zákonná lhůta pro dodatečné odeslání uplynula. */
    val lhutaPrekrocena: Boolean,
)

/** Výsledek jednoho průchodu frontou. */
public data class SouhrnFronty(val odeslano: Int, val opakovat: Int, val chyba: Int, val preskoceno: Int)
