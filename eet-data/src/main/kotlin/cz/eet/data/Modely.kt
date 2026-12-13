package cz.eet.data

import cz.eet.core.EetCredentials
import cz.eet.core.EetEnvironment
import cz.eet.core.EetVarovani
import cz.eet.data.db.Subjekt

public enum class ZpusobPlatby { HOTOVE, KARTA, QR }

public enum class StavTrzby {
    /** Ve frontě – ještě nemá POK. */
    CEKA,

    /** Má POK. */
    ODESLANO,

    /** Trvalá chyba – musí ji vyřešit uživatel a dát „Odeslat znovu“. */
    CHYBA,

    /** Tržba ukázkového subjektu – nikam se neposílá a nemá POK. */
    UKAZKA,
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
    /** Kdy je na řadě nejbližší pokus (epoch ms) – pro naplánování workeru; null = nic nečeká. */
    val pristiPokusMs: Long? = null,
    /** Tržby odmítnuté Finanční správou (stav CHYBA) – čekají na zásah uživatele. */
    val odmitnutych: Long = 0,
    /** Den nejstarší odmítnuté tržby – kam přehled tržeb otevřít. */
    val odmitnutaOd: java.time.LocalDate? = null,
)

/** Výsledek „Otestovat nastavení“. [prostredi] null = zpráva se ani neodeslala. */
public data class VysledekOvereni(
    val uspech: Boolean,
    val popis: String,
    val varovani: List<EetVarovani>,
    val prostredi: EetEnvironment?,
)

/** Výsledek jednoho průchodu frontou. */
public data class SouhrnFronty(val odeslano: Int, val opakovat: Int, val chyba: Int, val preskoceno: Int)

/** Ukázkový subjekt: bez certifikátu, jeho tržby se nikam neposílají. */
public val cz.eet.data.db.Subjekt.jeUkazka: Boolean
    get() = ukazka != 0L

/** Subjekt bere platební karty (jinak pokladna tlačítko „Karta“ nenabízí). */
public val cz.eet.data.db.Subjekt.bereKarty: Boolean
    get() = bere_karty != 0L

/** Pořadové číslo, které dostane příští tržba subjektu (předpona řady + číslo). */
public val cz.eet.data.db.Subjekt.dalsiPoradCis: String
    get() = (rada_porad_cis ?: "") + dalsi_porad_cis
