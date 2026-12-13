package cz.eet.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import cz.eet.data.db.EetDatabase
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Chyba při vytvoření nebo obnově zálohy; [message] je pro uživatele. */
public class ZalohaException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Jedna tabulka databáze: názvy sloupců a řádky (hodnoty jako text, null = NULL). */
public class Tabulka(public val sloupce: List<String>, public val radky: List<List<String?>>)

/** Certifikát subjektu v záloze – .p12 a jeho heslo; [alias] odpovídá `subjekt.cert_alias`. */
public class CertZaloha(public val alias: String, public val p12: ByteArray, public val heslo: CharArray)

/**
 * Úložiště certifikátů platformy (Android: [CertStore] v appce) – pro atomickou obnovu zálohy
 * v [ZalohaDb.obnovitVse].
 */
public interface UlozisteCertifikatu {
    /** Aliasy všech uložených certifikátů. */
    public fun aliasy(): Set<String>

    /** Uloží (nebo přepíše) certifikát pod jeho aliasem. */
    public fun ulozit(certifikat: CertZaloha)

    public fun smazat(alias: String)
}

/** Co obnova zálohy změní – ukazuje se před potvrzením. */
public data class DopadObnovy(
    /** Tržby v telefonu, které v záloze nejsou (obnova je smaže). */
    val trzebNavic: Int,
    /** Z nich neodeslané (čeká / odmítnutá) – ještě nemají POK. */
    val neodeslanychNavic: Int,
    /** Subjekty ze zálohy, jejichž certifikát v záloze chybí (po obnově ho bude třeba nahrát znovu). */
    val bezCertifikatu: List<String>,
)

/** Celý obsah zálohy před zašifrováním. */
public class ZalohaObsah(
    public val schema: Long,
    public val vytvoreno: Instant,
    public val tabulky: Map<String, Tabulka>,
    public val certifikaty: List<CertZaloha>,
) {
    public val pocetTrzeb: Int get() = tabulky["trzba"]?.radky?.size ?: 0
    public val pocetSubjektu: Int get() = tabulky["subjekt"]?.radky?.size ?: 0
}

/**
 * Šifrovaný soubor zálohy.
 *
 * Hlavička (čitelná, chráněná jako AAD): `EETZALOH`, verze, počet iterací, sůl, IV.
 * Tělo: GZIP obsahu zašifrovaný AES-256-GCM klíčem z hesla uživatele (PBKDF2-HMAC-SHA256).
 * Bez hesla nejde záloha přečíst – ani Google, ani nikdo jiný; heslo nejde obnovit.
 */
public object ZalohaFormat {
    private val MAGIC = "EETZALOH".toByteArray(Charsets.US_ASCII)
    private const val VERZE = 1
    public const val ITERACE: Int = 210_000
    private const val SUL = 16
    private const val IV = 12
    public const val MIN_DELKA_HESLA: Int = 8

    public fun zasifrovat(obsah: ZalohaObsah, heslo: CharArray, iterace: Int = ITERACE, random: SecureRandom = SecureRandom()): ByteArray {
        if (heslo.size < MIN_DELKA_HESLA) throw ZalohaException("Heslo zálohy musí mít aspoň $MIN_DELKA_HESLA znaků.")
        val sul = ByteArray(SUL).also(random::nextBytes)
        val iv = ByteArray(IV).also(random::nextBytes)
        val hlavicka = ByteArrayOutputStream().also { bos ->
            DataOutputStream(bos).use { o ->
                o.write(MAGIC); o.writeInt(VERZE); o.writeInt(iterace); o.write(sul); o.write(iv)
            }
        }.toByteArray()
        val plain = serializovat(obsah)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, klic(heslo, sul, iterace), GCMParameterSpec(128, iv))
            updateAAD(hlavicka)
        }
        val ct = cipher.doFinal(plain)
        plain.fill(0)
        return hlavicka + ct
    }

    public fun rozsifrovat(data: ByteArray, heslo: CharArray): ZalohaObsah {
        val inp = DataInputStream(data.inputStream())
        val hlavickaDelka = MAGIC.size + 4 + 4 + SUL + IV
        if (data.size <= hlavickaDelka) throw ZalohaException("Soubor není záloha EET Appky.")
        val magic = ByteArray(MAGIC.size).also { inp.readFully(it) }
        if (!magic.contentEquals(MAGIC)) throw ZalohaException("Soubor není záloha EET Appky.")
        val verze = inp.readInt()
        if (verze != VERZE) throw ZalohaException("Zálohu vytvořila novější verze appky – appku aktualizujte.")
        val iterace = inp.readInt()
        if (iterace !in 10_000..10_000_000) throw ZalohaException("Záloha je poškozená.")
        val sul = ByteArray(SUL).also { inp.readFully(it) }
        val iv = ByteArray(IV).also { inp.readFully(it) }
        val plain = try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, klic(heslo, sul, iterace), GCMParameterSpec(128, iv))
                updateAAD(data, 0, hlavickaDelka)
                doFinal(data, hlavickaDelka, data.size - hlavickaDelka)
            }
        } catch (e: GeneralSecurityException) {
            throw ZalohaException("Špatné heslo, nebo je záloha poškozená.", e)
        }
        return try {
            deserializovat(plain)
        } catch (e: IOException) {
            throw ZalohaException("Záloha je poškozená.", e)
        } finally {
            plain.fill(0)
        }
    }

    private fun klic(heslo: CharArray, sul: ByteArray, iterace: Int): SecretKeySpec {
        val spec = PBEKeySpec(heslo, sul, iterace, 256)
        try {
            val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(k, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun serializovat(o: ZalohaObsah): ByteArray = ByteArrayOutputStream().also { bos ->
        DataOutputStream(GZIPOutputStream(bos)).use { out ->
            out.writeLong(o.schema)
            out.writeLong(o.vytvoreno.toEpochMilli())
            out.writeInt(o.tabulky.size)
            o.tabulky.forEach { (nazev, t) ->
                out.str(nazev)
                out.writeInt(t.sloupce.size)
                t.sloupce.forEach { out.str(it) }
                out.writeInt(t.radky.size)
                t.radky.forEach { r ->
                    require(r.size == t.sloupce.size)
                    r.forEach { out.str(it) }
                }
            }
            out.writeInt(o.certifikaty.size)
            o.certifikaty.forEach { c ->
                out.str(c.alias)
                out.writeInt(c.p12.size)
                out.write(c.p12)
                out.str(String(c.heslo))
            }
        }
    }.toByteArray()

    private fun deserializovat(b: ByteArray): ZalohaObsah = DataInputStream(GZIPInputStream(b.inputStream())).use { inp ->
        val schema = inp.readLong()
        val vytvoreno = Instant.ofEpochMilli(inp.readLong())
        val tabulky = LinkedHashMap<String, Tabulka>()
        repeat(inp.pocet()) {
            val nazev = inp.str() ?: throw IOException("název tabulky")
            val sloupce = List(inp.pocet()) { inp.str() ?: throw IOException("sloupec") }
            val radky = List(inp.pocet()) { List(sloupce.size) { inp.str() } }
            tabulky[nazev] = Tabulka(sloupce, radky)
        }
        val certy = List(inp.pocet()) {
            val alias = inp.str() ?: throw IOException("alias")
            val p12 = ByteArray(inp.pocet()).also { inp.readFully(it) }
            CertZaloha(alias, p12, (inp.str() ?: "").toCharArray())
        }
        ZalohaObsah(schema, vytvoreno, tabulky, certy)
    }

    private fun DataOutputStream.str(s: String?) {
        if (s == null) {
            writeInt(-1)
        } else {
            val b = s.toByteArray(Charsets.UTF_8)
            writeInt(b.size)
            write(b)
        }
    }

    private fun DataInputStream.str(): String? {
        val n = readInt()
        if (n == -1) return null
        if (n < 0 || n > 50_000_000) throw IOException("délka")
        return String(ByteArray(n).also { readFully(it) }, Charsets.UTF_8)
    }

    private fun DataInputStream.pocet(): Int = readInt().also { if (it < 0 || it > 50_000_000) throw IOException("počet") }
}

/**
 * Export a obnova tabulek databáze pro zálohu. Pracuje se sloupci podle `PRAGMA table_info`,
 * takže záloha přežije přidání sloupců v novější verzi (chybějící sloupce dostanou výchozí hodnotu).
 */
public class ZalohaDb(
    private val db: EetDatabase,
    private val driver: SqlDriver,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    public fun export(): Map<String, Tabulka> = db.transactionWithResult {
        TABULKY.associateWith { tabulka ->
            val sloupce = sloupce(tabulka)
            val sql = "SELECT ${sloupce.joinToString { "\"$it\"" }} FROM $tabulka ORDER BY id"
            val radky = driver.executeQuery(null, sql, { c ->
                val out = mutableListOf<List<String?>>()
                while (c.next().value) out += List(sloupce.size) { c.getString(it) }
                QueryResult.Value(out)
            }, 0).value
            Tabulka(sloupce, radky)
        }
    }

    /**
     * Co obnova [obsah] udělá s daty v telefonu: které tržby z telefonu v záloze nejsou (shoda podle
     * identity tržby `eic_popl|id_jednotky|id_pokl|porad_cis|dat_trzby|castka`) a kterým subjektům
     * chybí certifikát. Nic nemění.
     */
    public fun dopad(obsah: ZalohaObsah): DopadObnovy {
        val vZaloze = obsah.tabulky["trzba"]?.let { t ->
            val i = IDENTITA.map { t.sloupce.indexOf(it) }
            if (i.any { it < 0 }) emptySet() else t.radky.map { r -> i.joinToString("|") { r[it].orEmpty() } }.toSet()
        }.orEmpty()
        val navic = db.trzbaQueries.vsechny().executeAsList().filter { it.stav != "UKAZKA" && it.identita() !in vZaloze }
        return DopadObnovy(
            trzebNavic = navic.size,
            neodeslanychNavic = navic.count { it.stav == "CEKA" || it.stav == "CHYBA" },
            bezCertifikatu = subjektyBezCertifikatu(obsah).map { it.second },
        )
    }

    /**
     * Ověří celou zálohu dřív, než se cokoli změní: verzi, tabulky a sloupce, certifikáty (.p12 jde
     * otevřít uloženým heslem). Vyhodí [ZalohaException] s popisem pro uživatele.
     */
    public fun zkontrolovat(obsah: ZalohaObsah) {
        if (obsah.schema > EetDatabase.Schema.version) {
            throw ZalohaException("Zálohu vytvořila novější verze appky – appku aktualizujte.")
        }
        for (tabulka in TABULKY) {
            val t = obsah.tabulky[tabulka] ?: throw ZalohaException("Záloha je neúplná (chybí tabulka $tabulka).")
            if ("id" !in t.sloupce || t.radky.any { it.size != t.sloupce.size }) throw ZalohaException("Záloha je poškozená ($tabulka).")
        }
        obsah.certifikaty.forEach { c ->
            try {
                cz.eet.core.EetCredentials.fromPkcs12(c.p12, c.heslo)
            } catch (e: cz.eet.core.EetCertificateException) {
                throw ZalohaException("Certifikát v záloze nejde otevřít (${e.message}). Data se neobnovila.", e)
            }
        }
    }

    /**
     * Obnoví databázi i certifikáty tak, aby se při chybě nic nezměnilo:
     * 1. ověří celou zálohu ([zkontrolovat]),
     * 2. uloží certifikáty ze zálohy vedle stávajících (alias je náhodný a obsah pod ním se nemění),
     * 3. v jedné transakci nahradí databázi ([obnovit]),
     * 4. teprve pak smaže certifikáty, na které už žádný subjekt neodkazuje.
     *
     * Když selže 2. nebo 3., certifikáty přidané v kroku 2 se smažou a databáze zůstane, jak byla.
     * Když proces skončí uprostřed, zůstanou nanejvýš nepoužité soubory certifikátů navíc.
     */
    public fun obnovitVse(obsah: ZalohaObsah, uloziste: UlozisteCertifikatu): List<String> {
        zkontrolovat(obsah)
        val puvodni = uloziste.aliasy()
        val pridane = obsah.certifikaty.map { it.alias }.filter { it !in puvodni }
        val noveRady = try {
            obsah.certifikaty.forEach(uloziste::ulozit)
            obnovit(obsah)
        } catch (e: Exception) {
            pridane.forEach { runCatching { uloziste.smazat(it) } }
            throw e as? ZalohaException ?: ZalohaException("Obnova selhala, data v telefonu zůstala beze změny (${e.message}).", e)
        }
        val pouzite = db.subjektQueries.vsechny().executeAsList().mapNotNull { it.cert_alias }.toSet()
        (uloziste.aliasy() - pouzite).forEach { runCatching { uloziste.smazat(it) } }
        return noveRady
    }

    /**
     * Smaže všechna data a nahradí je zálohou (v jedné transakci). Certifikáty řeší [obnovitVse].
     *
     * Pořadová čísla se nesmí opakovat, ale záloha může být starší než poslední odeslaná tržba
     * (třeba z jiného telefonu). Proto:
     * - pokladna (DIČ, jednotka, označení) se stejnou řadou je i v tomto zařízení → pokračuje se
     *   vyšším z obou čísel (tohle zařízení ví, kam až došlo),
     * - jinak (nový telefon, přeinstalace) se založí nová řada `Z<rrMMddHHmmss>-1`; číslo, které
     *   mezitím odešlo z jiného zařízení, tak nikdy nedostane jiná tržba.
     *
     * Když jsou v telefonu neodeslané (čekající nebo odmítnuté) tržby, které v záloze nejsou, obnova
     * se odmítne – smazaly by se a už by se neodeslaly. Nejdřív je třeba je odeslat.
     *
     * Subjekt, jehož certifikát v záloze chybí, je po obnově bez certifikátu (ne s odkazem na
     * neexistující soubor). Vrací názvy subjektů, kterým začala nová řada (pro upozornění uživatele).
     */
    public fun obnovit(obsah: ZalohaObsah): List<String> {
        if (obsah.schema > EetDatabase.Schema.version) {
            throw ZalohaException("Zálohu vytvořila novější verze appky – appku aktualizujte.")
        }
        val bezCertifikatu = subjektyBezCertifikatu(obsah).map { it.first }.toSet()
        return db.transactionWithResult {
            // Neodeslané tržby, které v záloze nejsou, by obnova smazala a už by se neodeslaly.
            // Kontrola je uvnitř transakce, aby ji nepředběhla tržba uložená mezi náhledem a obnovou.
            val neodeslane = dopad(obsah).neodeslanychNavic
            if (neodeslane > 0) throw ZalohaException(zakazanoNeodeslane(neodeslane))
            val puvodniRady = db.subjektQueries.vsechny().executeAsList()
            TABULKY.reversed().forEach { driver.execute(null, "DELETE FROM $it", 0) }
            TABULKY.forEach { tabulka ->
                val t = obsah.tabulky[tabulka] ?: return@forEach
                val mistni = sloupce(tabulka).toSet()
                val indexy = t.sloupce.indices.filter { t.sloupce[it] in mistni }
                val sql = "INSERT INTO $tabulka (${indexy.joinToString { "\"${t.sloupce[it]}\"" }}) " +
                    "VALUES (${indexy.joinToString { "?" }})"
                t.radky.forEach { r ->
                    driver.execute(null, sql, indexy.size) {
                        indexy.forEachIndexed { i, sl -> bindString(i, r[sl]) }
                    }
                }
            }
            val novaRada = novaRada(clock.instant())
            val nove = mutableListOf<String>()
            db.subjektQueries.vsechny().executeAsList().forEach { s ->
                if (s.id.toString() in bezCertifikatu) db.subjektQueries.nastavitCertifikat(null, null, s.id)
                val mistni = puvodniRady.firstOrNull {
                    it.dic == s.dic && it.id_jednotky == s.id_jednotky && it.id_pokl == s.id_pokl &&
                        it.rada_porad_cis == s.rada_porad_cis
                }
                if (mistni != null) {
                    db.subjektQueries.nastavitRadu(s.rada_porad_cis, maxOf(s.dalsi_porad_cis, mistni.dalsi_porad_cis), s.id)
                } else {
                    db.subjektQueries.nastavitRadu(novaRada, 1, s.id)
                    nove += s.nazev
                }
            }
            nove
        }.also { driver.notifyListeners(*TABULKY.toTypedArray()) }
    }

    /** (id, název) subjektů ze zálohy, které mají `cert_alias`, ale certifikát v záloze není. */
    private fun subjektyBezCertifikatu(obsah: ZalohaObsah): List<Pair<String, String>> {
        val t = obsah.tabulky["subjekt"] ?: return emptyList()
        val iId = t.sloupce.indexOf("id")
        val iNazev = t.sloupce.indexOf("nazev")
        val iAlias = t.sloupce.indexOf("cert_alias")
        if (iId < 0 || iAlias < 0) return emptyList()
        val aliasy = obsah.certifikaty.map { it.alias }.toSet()
        return t.radky.filter { r -> r[iAlias] != null && r[iAlias] !in aliasy }
            .map { r -> r[iId].orEmpty() to (if (iNazev >= 0) r[iNazev].orEmpty() else "?") }
    }

    private fun sloupce(tabulka: String): List<String> =
        driver.executeQuery(null, "PRAGMA table_info($tabulka)", { c ->
            val out = mutableListOf<String>()
            while (c.next().value) out += c.getString(1)!!
            QueryResult.Value(out)
        }, 0).value

    public companion object {
        /** Pořadí kvůli cizím klíčům: nejdřív subjekty, pak tržby. */
        public val TABULKY: List<String> = listOf("subjekt", "trzba")

        /** Proč obnova nejde (pro uživatele). */
        public fun zakazanoNeodeslane(pocet: Int): String =
            "Obnova nejde: v telefonu jsou neodeslané tržby ($pocet), které v záloze nejsou – obnova by je smazala " +
                "a už by se neodeslaly. Nejdřív je odešlete (Tržby → Odeslat znovu), pak zálohu obnovte."

        /** Sloupce, které tvoří identitu tržby (pořadí jako ve specifikaci). */
        private val IDENTITA = listOf("eic_popl", "id_jednotky", "id_pokl", "porad_cis", "dat_trzby", "castka")

        /** Předpona nové řady pořadových čísel, např. `Z270201101530-` (max. 25 znaků i s číslem). */
        public fun novaRada(cas: Instant, zona: ZoneId = ZoneId.of("Europe/Prague")): String =
            "Z" + DateTimeFormatter.ofPattern("yyMMddHHmmss").format(cas.atZone(zona)) + "-"
    }
}
