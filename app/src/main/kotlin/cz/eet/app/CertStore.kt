package cz.eet.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import cz.eet.core.EetCertificateException
import cz.eet.core.EetCredentials
import cz.eet.core.EetEnvironment
import cz.eet.data.CertifikatProvider
import cz.eet.data.db.Subjekt
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Úložiště certifikátů subjektů.
 *
 * Soubor .p12 i jeho heslo se ukládají do soukromé složky appky zašifrované klíčem AES-256-GCM
 * z Android Keystore (klíč nejde ze zařízení vyexportovat). Původní .p12 si držíme proto, aby šel
 * později zálohovat zašifrovaný heslem uživatele (krok 5); do Keystore samotného by se exportovat
 * nedal.
 */
class CertStore(context: Context) : CertifikatProvider {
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
        val plain = ByteArrayOutputStream().also { bos ->
            DataOutputStream(bos).use { out ->
                val h = String(heslo).toByteArray(Charsets.UTF_8)
                out.writeInt(h.size)
                out.write(h)
                out.writeInt(p12.size)
                out.write(p12)
            }
        }.toByteArray()
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, klic()) }
        val ct = cipher.doFinal(plain)
        plain.fill(0)
        File(dir, "$alias.bin").writeBytes(cipher.iv + ct)
        cache[alias] = creds
        return info(alias, creds)
    }

    fun info(alias: String): Info? = try {
        info(alias, nacist(alias))
    } catch (e: EetCertificateException) {
        null
    }

    fun smazat(alias: String) {
        cache.remove(alias)
        File(dir, "$alias.bin").delete()
    }

    override fun certifikat(subjekt: Subjekt): EetCredentials {
        val alias = subjekt.cert_alias ?: throw EetCertificateException("Subjekt „${subjekt.nazev}“ nemá nahraný certifikát.")
        return nacist(alias)
    }

    private fun info(alias: String, c: EetCredentials) = Info(alias, c.eic, c.validTo, c.environment, c.issuer)

    private fun nacist(alias: String): EetCredentials = cache.getOrPut(alias) {
        val f = File(dir, "$alias.bin")
        if (!f.exists()) throw EetCertificateException("Soubor certifikátu chybí, nahrajte ho znovu.")
        val data = f.readBytes()
        val plain = try {
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, klic(), GCMParameterSpec(128, data, 0, IV_LEN))
                doFinal(data, IV_LEN, data.size - IV_LEN)
            }
        } catch (e: Exception) {
            throw EetCertificateException("Certifikát nejde dešifrovat (${e.javaClass.simpleName}), nahrajte ho znovu.", e)
        }
        DataInputStream(plain.inputStream()).use { inp ->
            val heslo = ByteArray(inp.readInt()).also { inp.readFully(it) }
            val p12 = ByteArray(inp.readInt()).also { inp.readFully(it) }
            val chars = String(heslo, Charsets.UTF_8).toCharArray()
            try {
                EetCredentials.fromPkcs12(p12, chars)
            } finally {
                heslo.fill(0)
                chars.fill(' ')
                plain.fill(0)
            }
        }
    }

    private fun klic(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "eet-certifikaty"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LEN = 12
    }
}
