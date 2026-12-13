package cz.eet.app

import android.content.Context
import cz.eet.core.EetCertificateException
import cz.eet.core.EetCredentials
import cz.eet.core.EetEnvironment
import cz.eet.data.CertZaloha
import cz.eet.data.CertifikatProvider
import cz.eet.data.UlozisteCertifikatu
import cz.eet.data.db.Subjekt
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Úložiště certifikátů subjektů.
 *
 * Soubor .p12 i jeho heslo se ukládají do soukromé složky appky zašifrované [Trezor]em (klíč
 * z Android Keystore). Původní .p12 si držíme proto, aby šel zálohovat zašifrovaný heslem
 * uživatele; z Keystore samotného by se exportovat nedal.
 */
class CertStore(context: Context) : CertifikatProvider, UlozisteCertifikatu {
    private val dir = File(context.filesDir, "certs").apply { mkdirs() }
    private val cache = ConcurrentHashMap<String, EetCredentials>()

    data class Info(
        val alias: String,
        val eic: String?,
        val platnostDo: Instant,
        val prostredi: EetEnvironment,
        val vydavatel: String,
    )

    /** Otevře .p12 heslem (kontrola), uloží zašifrovaně a vrátí údaje z certifikátu. */
    fun importovat(p12: ByteArray, heslo: CharArray): Info {
        val creds = EetCredentials.fromPkcs12(p12, heslo)
        val alias = "cert-" + UUID.randomUUID()
        ulozit(alias, p12, heslo)
        cache[alias] = creds
        return info(alias, creds)
    }

    fun info(alias: String): Info? = try {
        info(alias, nacist(alias))
    } catch (e: EetCertificateException) {
        null
    }

    override fun smazat(alias: String) {
        cache.remove(alias)
        File(dir, "$alias.bin").delete()
    }

    override fun aliasy(): Set<String> =
        dir.listFiles()?.map { it.name }?.filter { it.endsWith(".bin") }?.map { it.removeSuffix(".bin") }?.toSet().orEmpty()

    /** Obnova ze zálohy: uloží certifikát pod jeho aliasem (viz ZalohaDb.obnovitVse). */
    override fun ulozit(certifikat: CertZaloha) {
        cache.remove(certifikat.alias)
        ulozit(certifikat.alias, certifikat.p12, certifikat.heslo)
    }

    /** Certifikát pro zálohu (.p12 + heslo), nebo null, když soubor chybí či nejde dešifrovat. */
    fun exportovat(alias: String): CertZaloha? = try {
        val (heslo, p12) = surova(alias)
        CertZaloha(alias, p12, heslo)
    } catch (e: EetCertificateException) {
        null
    }

    override fun certifikat(subjekt: Subjekt): EetCredentials {
        val alias = subjekt.cert_alias ?: throw EetCertificateException("Subjekt „${subjekt.nazev}“ nemá nahraný certifikát.")
        return nacist(alias)
    }

    private fun info(alias: String, c: EetCredentials) = Info(alias, c.eic, c.validTo, c.environment, c.issuer)

    private fun ulozit(alias: String, p12: ByteArray, heslo: CharArray) {
        require(alias.matches(Regex("[A-Za-z0-9-]+"))) { "Neplatný alias certifikátu." }
        val plain = ByteArrayOutputStream().also { bos ->
            DataOutputStream(bos).use { out ->
                val h = String(heslo).toByteArray(Charsets.UTF_8)
                out.writeInt(h.size)
                out.write(h)
                out.writeInt(p12.size)
                out.write(p12)
            }
        }.toByteArray()
        // Zápis přes dočasný soubor a přejmenování: po pádu uprostřed nezůstane poloviční certifikát.
        val docasny = File(dir, "$alias.tmp")
        docasny.writeBytes(Trezor.zasifrovat(plain))
        plain.fill(0)
        if (!docasny.renameTo(File(dir, "$alias.bin"))) {
            docasny.delete()
            throw java.io.IOException("Certifikát se nepodařilo uložit.")
        }
    }

    private fun surova(alias: String): Pair<CharArray, ByteArray> {
        val f = File(dir, "$alias.bin")
        if (!f.exists()) throw EetCertificateException("Soubor certifikátu chybí, nahrajte ho znovu.")
        val plain = try {
            Trezor.rozsifrovat(f.readBytes())
        } catch (e: Exception) {
            throw EetCertificateException("Certifikát nejde dešifrovat (${e.javaClass.simpleName}), nahrajte ho znovu.", e)
        }
        return try {
            DataInputStream(plain.inputStream()).use { inp ->
                val heslo = ByteArray(inp.readInt()).also { inp.readFully(it) }
                val p12 = ByteArray(inp.readInt()).also { inp.readFully(it) }
                String(heslo, Charsets.UTF_8).toCharArray().also { heslo.fill(0) } to p12
            }
        } finally {
            plain.fill(0)
        }
    }

    private fun nacist(alias: String): EetCredentials = cache.getOrPut(alias) {
        val (heslo, p12) = surova(alias)
        try {
            EetCredentials.fromPkcs12(p12, heslo)
        } finally {
            heslo.fill(' ')
        }
    }
}
