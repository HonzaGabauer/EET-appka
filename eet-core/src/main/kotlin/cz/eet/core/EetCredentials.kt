package cz.eet.core

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.PrivateKey
import java.security.UnrecoverableKeyException
import java.security.cert.X509Certificate
import java.time.Instant
import javax.security.auth.x500.X500Principal

/**
 * Privátní klíč a pokladní certifikát pro podpis zpráv.
 *
 * Klíč může být i neexportovatelný (Android Keystore) – podpis jde přes `java.security.Signature`.
 */
public class EetCredentials(
    public val privateKey: PrivateKey,
    public val certificate: X509Certificate,
) {
    /** DIČ z certifikátu (CN=CZ…), nebo null. Pro kontrolu shody s `eic_popl` (varování 1). */
    public val eic: String? get() = eicFromSubject(certificate.subjectX500Principal)

    public val validFrom: Instant get() = certificate.notBefore.toInstant()
    public val validTo: Instant get() = certificate.notAfter.toInstant()
    public val issuer: String get() = certificate.issuerX500Principal.getName(X500Principal.RFC2253)

    /**
     * Prostředí, pro které je certifikát vydaný. Testovací vydává „playground EETv2 NCA SubCA …“,
     * ostré „EETv2 NCA SubCA …“. Brána přijme jen certifikát svého prostředí – jinak chyba 4.
     */
    public val environment: EetEnvironment
        get() = if (issuer.contains("playground", ignoreCase = true)) EetEnvironment.PLAYGROUND else EetEnvironment.PRODUCTION

    public companion object {
        private val CN_EIC = Regex("(?:^|,)\\s*CN=(CZ[0-9]{8,10})\\s*(?:,|$)")

        internal fun eicFromSubject(subject: X500Principal): String? =
            CN_EIC.find(subject.getName(X500Principal.RFC2253))?.groupValues?.get(1)

        /**
         * Načte klíč a certifikát z PKCS#12 (.p12 z DIS+ / portálu EET).
         * @throws EetCertificateException špatné heslo, poškozený soubor nebo chybí klíč.
         */
        public fun fromPkcs12(p12: ByteArray, password: CharArray): EetCredentials {
            val ks = try {
                KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(p12), password) }
            } catch (e: IOException) {
                val wrongPassword = e.cause is UnrecoverableKeyException ||
                    e.message?.contains("password", ignoreCase = true) == true
                throw EetCertificateException(
                    if (wrongPassword) "Špatné heslo k certifikátu." else "Soubor certifikátu nejde přečíst (není to platný .p12?).",
                    e,
                )
            } catch (e: GeneralSecurityException) {
                throw EetCertificateException("Soubor certifikátu nejde přečíst: ${e.message}", e)
            }
            for (alias in ks.aliases().toList()) {
                if (!ks.isKeyEntry(alias)) continue
                val key = try {
                    ks.getKey(alias, password)
                } catch (e: UnrecoverableKeyException) {
                    throw EetCertificateException("Špatné heslo k privátnímu klíči.", e)
                } as? PrivateKey ?: continue
                val cert = ks.getCertificate(alias) as? X509Certificate
                    ?: throw EetCertificateException("V souboru .p12 chybí certifikát k privátnímu klíči.")
                return EetCredentials(key, cert)
            }
            throw EetCertificateException("V souboru .p12 nebyl nalezen privátní klíč.")
        }
    }
}

public class EetCertificateException(message: String, cause: Throwable? = null) : Exception(message, cause)

public enum class EetEnvironment(public val endpoint: String) {
    PLAYGROUND("https://pg.trzbyeet.gov.cz/eet/services/EETServiceSOAP/v4"),
    PRODUCTION("https://trzbyeet.gov.cz/eet/services/EETServiceSOAP/v4"),
    ;

    public companion object {
        public const val SOAP_ACTION: String = "http://fs.gov.cz/eet/OdeslaniTrzby"
        public const val CONTENT_TYPE: String = "text/xml; charset=utf-8"
    }
}
