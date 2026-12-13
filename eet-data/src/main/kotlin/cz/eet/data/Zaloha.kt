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

/** Co obnova zálohy udělá s daty v telefonu – ukazuje se před potvrzením. */
public data class DopadObnovy(
    /** Tržby v telefonu, které v záloze nejsou – obnova je zachová (sloučí se zálohou). */
    val trzebNavic: Int,
    /** Z nich neodeslané (čeká / odmítnutá) – po obnově se dál odesílají. */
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
     * Co obnova [obsah] udělá s daty v telefonu: které tržby z telefonu v záloze nejsou a zachovají se
     * (shoda podle identity tržby `eic_popl|id_jednotky|id_pokl|porad_cis|dat_trzby|castka`) a kterým
     * subjektům bude chybět certifikát. Nic nemění.
     */
    public fun dopad(obsah: ZalohaObsah): DopadObnovy {
        val vZaloze = obsah.tabulky["trzba"]?.let { t ->
            val i = IDENTITA.map { t.sloupce.indexOf(it) }
            if (i.any { it < 0 }) emptySet() else t.radky.map { r -> i.joinToString("|") { r[it].orEmpty() } }.toSet()
        }.orEmpty()
        val navic = db.trzbaQueries.vsechny().executeAsList().filter { it.stav != "UKAZKA" && it.identita() !in vZaloze }
        // Subjekt bez certifikátu v záloze, který má certifikát v telefonu, ho po sloučení mít bude.
        val mistniSCert = db.subjektQueries.vsechny().executeAsList().filter { it.cert_alias != null }
        val ts = obsah.tabulky["subjekt"]
        fun maMistniCert(id: String): Boolean {
            val t = ts ?: return false
            val r = t.radky.firstOrNull { it[t.sloupce.indexOf("id")] == id } ?: return false
            fun v(n: String) = t.sloupce.indexOf(n).let { if (it < 0) null else r[it] }
            return mistniSCert.any { it.dic == v("dic") && it.id_jednotky.toString() == v("id_jednotky") && it.id_pokl == v("id_pokl") }
        }
        return DopadObnovy(
            trzebNavic = navic.size,
            neodeslanychNavic = navic.count { it.stav == "CEKA" || it.stav == "CHYBA" },
            bezCertifikatu = subjektyBezCertifikatu(obsah).filterNot { maMistniCert(it.first) }.map { it.second },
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
     * 3. v jedné transakci vloží zálohu a sloučí s ní data z telefonu ([obnovit]),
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
     * Obnoví zálohu a sloučí s ní data, která už v telefonu jsou (v jedné transakci; viz [sloucit]).
     * Certifikáty řeší [obnovitVse].
     *
     * Pořadová čísla se nesmí opakovat, ale záloha může být starší než poslední odeslaná tržba
     * (třeba z jiného telefonu). Proto:
     * - pokladna (DIČ, jednotka, označení) se stejnou řadou je i v tomto zařízení → pokračuje se
     *   vyšším z obou čísel (tohle zařízení ví, kam až došlo),
     * - jinak (nový telefon, přeinstalace) se založí nová řada `Z<rrMMddHHmmss>-1`; číslo, které
     *   mezitím odešlo z jiného zařízení, tak nikdy nedostane jiná tržba.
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
            val puvodniRady = db.subjektQueries.vsechny().executeAsList()
            val mistniData = export() // tržby a subjekty z telefonu – po vložení zálohy se k ní přidají
            TABULKY.reversed().forEach { driver.execute(null, "DELETE FROM $it", 0) }
            TABULKY.forEach { tabulka ->
                val t = obsah.tabulky[tabulka] ?: return@forEach
                vlozitRadky(tabulka, t.sloupce, t.radky, bezId = false)
            }
            subjektyBezCertifikatuNull(bezCertifikatu)
            sloucit(mistniData)
            val novaRada = novaRada(clock.instant())
            val nove = mutableListOf<String>()
            db.subjektQueries.vsechny().executeAsList().forEach { s ->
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

    private fun subjektyBezCertifikatuNull(ids: Set<String>) {
        ids.mapNotNull { it.toLongOrNull() }.forEach { db.subjektQueries.nastavitCertifikat(null, null, it) }
    }

    /** Vloží řádky (jen sloupce, které tabulka v této verzi má); [bezId] = id přidělí databáze. Vrací nová id. */
    private fun vlozitRadky(tabulka: String, sloupceZdroj: List<String>, radky: List<List<String?>>, bezId: Boolean): List<Long> {
        val mistni = sloupce(tabulka).toSet()
        val indexy = sloupceZdroj.indices.filter { sloupceZdroj[it] in mistni && !(bezId && sloupceZdroj[it] == "id") }
        val sql = "INSERT INTO $tabulka (${indexy.joinToString { "\"${sloupceZdroj[it]}\"" }}) " +
            "VALUES (${indexy.joinToString { "?" }})"
        return radky.map { r ->
            driver.execute(null, sql, indexy.size) {
                indexy.forEachIndexed { i, sl -> bindString(i, r[sl]) }
            }
            db.subjektQueries.posledniId().executeAsOne()
        }
    }

    /**
     * Sloučí data, která byla v telefonu před obnovou ([mistni]), do právě vložené zálohy. Nic z
     * telefonu se neztratí:
     * - subjekt se páruje podle DIČ + evidenční jednotky + pokladny; nespárovaný se přidá jako nový
     *   (i s certifikátem). U spárovaného platí nastavení ze zálohy; certifikát zůstane ten s delší
     *   platností (nový certifikát nahraný po záloze se tak neztratí);
     * - tržba se páruje podle identity (`eic_popl|id_jednotky|id_pokl|porad_cis|dat_trzby|castka`).
     *   U shody platí „pokročilejší“ stav (odeslaná > odmítnutá > čekající) a vyšší počet pokusů,
     *   takže se už odeslaná tržba nepošle znovu a opakování má `prvni_zaslani="false"`.
     *   Tržba, která v záloze není, se přidá; storna se přepojí na nová id;
     * - stejné pořadové číslo u téhož subjektu s jinými údaji = dvě různé tržby → [ZalohaException]
     *   a celá obnova se vrátí (nic se nezmění).
     */
    private fun sloucit(mistni: Map<String, Tabulka>) {
        val ts = mistni.getValue("subjekt")
        val col = { t: Tabulka, n: String -> t.sloupce.indexOf(n) }
        val mapaSubjektu = HashMap<String, Long>() // id v telefonu → id po obnově
        val zaloha = db.subjektQueries.vsechny().executeAsList()
        ts.radky.forEach { r ->
            val dic = r[col(ts, "dic")]
            val jednotka = r[col(ts, "id_jednotky")]?.toLongOrNull()
            val pokl = r[col(ts, "id_pokl")]
            val shoda = zaloha.firstOrNull { it.dic == dic && it.id_jednotky == jednotka && it.id_pokl == pokl }
            if (shoda == null) {
                mapaSubjektu[r[col(ts, "id")]!!] = vlozitRadky("subjekt", ts.sloupce, listOf(r), bezId = true).single()
            } else {
                mapaSubjektu[r[col(ts, "id")]!!] = shoda.id
                val alias = r[col(ts, "cert_alias")]
                val platnost = r[col(ts, "cert_platnost_do")]?.toLongOrNull()
                val aktualni = db.subjektQueries.podleId(shoda.id).executeAsOne()
                if (alias != null && (aktualni.cert_alias == null || (platnost ?: 0) > (aktualni.cert_platnost_do ?: 0))) {
                    db.subjektQueries.nastavitCertifikat(alias, platnost, shoda.id)
                }
            }
        }

        val tt = mistni.getValue("trzba")
        val iId = col(tt, "id")
        val iSubj = col(tt, "subjekt_id")
        val iStorno = col(tt, "storno_k")
        val identitaRadku = { r: List<String?> -> IDENTITA.joinToString("|") { r[col(tt, it)].orEmpty() } }
        val podleIdentity = db.trzbaQueries.vsechny().executeAsList().associateBy { it.identita() }.toMutableMap()
        val mapaTrzeb = HashMap<String, Long>()
        // Vzestupně podle id: původní tržba je vždy dřív než její storno.
        tt.radky.sortedBy { it[iId]!!.toLong() }.forEach { r ->
            val subjekt = mapaSubjektu[r[iSubj]] ?: throw ZalohaException("Záloha nejde sloučit s daty v telefonu (tržba bez subjektu).")
            val radek = r.toMutableList().also { it[iSubj] = subjekt.toString() }
            val shoda = podleIdentity[identitaRadku(radek)]
            if (shoda != null && shoda.subjekt_id == subjekt) {
                mapaTrzeb[r[iId]!!] = shoda.id
                prevzitStav(shoda, tt, r)
                return@forEach
            }
            val porad = r[col(tt, "porad_cis")]!!
            val kolize = db.trzbaQueries.podleCisla(subjekt, porad).executeAsOneOrNull()
            if (kolize != null) {
                val nazev = db.subjektQueries.podleId(subjekt).executeAsOne().nazev
                throw ZalohaException(
                    "Zálohu nejde sloučit s daty v telefonu: tržba č. $porad subjektu „$nazev“ je v záloze i v telefonu, " +
                        "ale s jinými údaji (záloha je nejspíš z jiného zařízení se stejnou řadou čísel). Nic se nezměnilo.",
                )
            }
            if (iStorno >= 0) radek[iStorno] = r[iStorno]?.let { puvodni -> mapaTrzeb[puvodni]?.toString() }
            val noveId = vlozitRadky("trzba", tt.sloupce, listOf(radek), bezId = true).single()
            mapaTrzeb[r[iId]!!] = noveId
            db.trzbaQueries.podleId(noveId).executeAsOne().let { podleIdentity[it.identita()] = it }
        }
    }

    /** U téže tržby převezme z telefonu pokročilejší stav (odeslaná > odmítnutá > čekající) a vyšší počet pokusů. */
    private fun prevzitStav(vZaloze: cz.eet.data.db.Trzba, tt: Tabulka, r: List<String?>) {
        fun v(n: String) = tt.sloupce.indexOf(n).let { if (it < 0) null else r[it] }
        val poradi = mapOf("CEKA" to 1, "CHYBA" to 2, "ODESLANO" to 3)
        val stav = v("stav") ?: return
        val pokusy = maxOf(vZaloze.pocet_pokusu, v("pocet_pokusu")?.toLongOrNull() ?: 0)
        if ((poradi[stav] ?: 0) > (poradi[vZaloze.stav] ?: 0)) {
            db.trzbaQueries.prevzitStav(
                stav = stav, pok = v("pok"), pokTest = v("pok_test")?.toLongOrNull() ?: 0,
                pocetPokusu = pokusy, chyba = v("posledni_chyba"), kod = v("posledni_kod")?.toLongOrNull(),
                varovani = v("varovani"), id = vZaloze.id,
            )
        } else if (pokusy != vZaloze.pocet_pokusu) {
            db.trzbaQueries.nastavitPokusy(pokusy, vZaloze.id)
        }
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

        /** Sloupce, které tvoří identitu tržby (pořadí jako ve specifikaci). */
        private val IDENTITA = listOf("eic_popl", "id_jednotky", "id_pokl", "porad_cis", "dat_trzby", "castka")

        /** Předpona nové řady pořadových čísel, např. `Z270201101530-` (max. 25 znaků i s číslem). */
        public fun novaRada(cas: Instant, zona: ZoneId = ZoneId.of("Europe/Prague")): String =
            "Z" + DateTimeFormatter.ofPattern("yyMMddHHmmss").format(cas.atZone(zona)) + "-"
    }
}
