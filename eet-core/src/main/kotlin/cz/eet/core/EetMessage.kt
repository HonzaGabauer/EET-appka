package cz.eet.core

import cz.eet.core.C14nWriter.Companion.attr
import java.security.MessageDigest
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** Podepsaná datová zpráva připravená k odeslání (celá SOAP obálka v UTF-8). */
public class EetZprava(
    /** `uuid_zpravy` – při každém odeslání i opakování nové. */
    public val uuidZpravy: UUID,
    public val datOdesl: String,
    public val xml: String,
) {
    public val bytes: ByteArray get() = xml.toByteArray(Charsets.UTF_8)
}

/**
 * Sestaví a podepíše datovou zprávu EET 2.0 (SOAP 1.1, WS-Security, XML-DSig).
 *
 * Podepisuje se jen `soap:Body` (spec kap. 5.2): Exclusive C14N, SHA-256, RSA-SHA256,
 * certifikát v `wsse:BinarySecurityToken`. Body i SignedInfo generujeme rovnou v kanonické podobě
 * ([C14nWriter]), takže nepotřebujeme knihovnu na XML podpis (na Androidu `javax.xml.crypto` není).
 */
public object EetMessageBuilder {
    public const val NS_EET: String = "http://fs.gov.cz/eet/schema/v4"
    internal const val NS_SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
    internal const val NS_WSSE = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
    internal const val NS_WSU = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
    internal const val NS_DS = "http://www.w3.org/2000/09/xmldsig#"
    internal const val ALG_EXC_C14N = "http://www.w3.org/2001/10/xml-exc-c14n#"
    internal const val ALG_RSA_SHA256 = "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256"
    internal const val ALG_SHA256 = "http://www.w3.org/2001/04/xmlenc#sha256"
    internal const val BASE64_BINARY =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary"
    internal const val X509V3 = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-x509-token-profile-1.0#X509v3"

    /**
     * Nejvyšší velikost celé zprávy včetně obálky. Spec uvádí „12 kB“; bereme konzervativně
     * 12 000 bajtů. Běžná zpráva má kolem 4 kB, limit hlídá hlavně neobvykle velké certifikáty.
     */
    public const val MAX_MESSAGE_BYTES: Int = 12_000

    /**
     * @param prvniZaslani true jen u prvního pokusu o odeslání dané tržby.
     * @param overeni true = ověřovací režim (nic se neeviduje, úspěch = chyba s kódem 0).
     * @throws EetValidationException neplatná data nebo příliš velká zpráva.
     */
    public fun build(
        trzba: Trzba,
        credentials: EetCredentials,
        prvniZaslani: Boolean,
        overeni: Boolean = false,
        uuidZpravy: UUID = UUID.randomUUID(),
        datOdesl: Instant = Instant.now(),
    ): EetZprava {
        trzba.validate()
        val datOdeslText = EetFormat.dateTime(datOdesl)
        val bodyId = "Body-$uuidZpravy"
        val tokenId = "X509-$uuidZpravy"

        val body = canonicalBody(trzba, uuidZpravy, datOdeslText, prvniZaslani, overeni, bodyId)
        val digest = b64(MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8)))
        val signedInfo = canonicalSignedInfo(bodyId, digest)
        val signatureValue = Signature.getInstance("SHA256withRSA").run {
            initSign(credentials.privateKey)
            update(signedInfo.toByteArray(Charsets.UTF_8))
            b64(sign())
        }
        val certB64 = b64(credentials.certificate.encoded)

        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<soap:Envelope xmlns:soap=\"").append(NS_SOAP).append("\">")
            append("<soap:Header>")
            append("<wsse:Security xmlns:wsse=\"").append(NS_WSSE).append("\" xmlns:wsu=\"").append(NS_WSU)
            append("\" soap:mustUnderstand=\"1\">")
            append("<wsse:BinarySecurityToken EncodingType=\"").append(BASE64_BINARY)
            append("\" ValueType=\"").append(X509V3).append("\" wsu:Id=\"").append(tokenId).append("\">")
            append(certB64)
            append("</wsse:BinarySecurityToken>")
            append("<ds:Signature xmlns:ds=\"").append(NS_DS).append("\" Id=\"SIG-").append(uuidZpravy).append("\">")
            append(signedInfo)
            append("<ds:SignatureValue>").append(signatureValue).append("</ds:SignatureValue>")
            append("<ds:KeyInfo><wsse:SecurityTokenReference>")
            append("<wsse:Reference URI=\"#").append(tokenId).append("\" ValueType=\"").append(X509V3).append("\"/>")
            append("</wsse:SecurityTokenReference></ds:KeyInfo>")
            append("</ds:Signature>")
            append("</wsse:Security>")
            append("</soap:Header>")
            append(body)
            append("</soap:Envelope>")
        }
        checkSize(xml)
        return EetZprava(uuidZpravy, datOdeslText, xml)
    }

    /** Kontrola limitu velikosti celé zprávy (spec 2.2.3 bod 5, chyba 7). */
    public fun checkSize(xml: String) {
        val size = xml.toByteArray(Charsets.UTF_8).size
        if (size > MAX_MESSAGE_BYTES) {
            throw EetValidationException(
                "Datová zpráva má $size bajtů, limit EET je $MAX_MESSAGE_BYTES. Zkontrolujte certifikát.",
            )
        }
    }

    /** Kanonická podoba `soap:Body` (exc-c14n) – přesně tyto bajty se hashují i vkládají do obálky. */
    internal fun canonicalBody(
        trzba: Trzba,
        uuidZpravy: UUID,
        datOdesl: String,
        prvniZaslani: Boolean,
        overeni: Boolean,
        bodyId: String,
    ): String {
        val hlavicka = buildList {
            add(attr("uuid_zpravy", uuidZpravy.toString()))
            add(attr("dat_odesl", datOdesl))
            add(attr("prvni_zaslani", prvniZaslani.toString()))
            if (overeni) add(attr("overeni", "true"))
        }
        val data = buildList {
            add(attr("eic_popl", trzba.eicPopl))
            trzba.eicPoverujiciho?.let { add(attr("eic_poverujiciho", it)) }
            trzba.povereniVicePopl?.let { add(attr("povereni_vice_popl", it.toString())) }
            add(attr("id_jednotky", trzba.idJednotky.toString()))
            add(attr("id_pokl", trzba.idPokl))
            add(attr("porad_cis", trzba.poradCis))
            add(attr("dat_trzby", trzba.datTrzby))
            add(attr("celk_trzba", EetFormat.amount(trzba.celkTrzbaHalere)))
            trzba.urcenoCerpZuctHalere?.let { add(attr("urceno_cerp_zuct", EetFormat.amount(it))) }
            trzba.cerpZuctHalere?.let { add(attr("cerp_zuct", EetFormat.amount(it))) }
        }
        for (a in hlavicka + data) {
            if (!EetFormat.isAllowedText(a.value)) {
                throw EetValidationException("Položka ${a.qName} obsahuje nepovolené znaky (jen ASCII bez diakritiky).")
            }
        }
        return C14nWriter()
            .start(
                "soap:Body",
                namespaces = mapOf("soap" to NS_SOAP, "wsu" to NS_WSU),
                attrs = listOf(C14nWriter.Attr(NS_WSU, "wsu:Id", bodyId)),
            )
            .start("eet:Trzba", namespaces = mapOf("eet" to NS_EET))
            .empty("eet:Hlavicka", attrs = hlavicka)
            .empty("eet:Data", attrs = data)
            .end()
            .end()
            .toString()
    }

    /** Kanonická podoba `ds:SignedInfo` (exc-c14n) – podepisují se přesně tyto bajty. */
    internal fun canonicalSignedInfo(bodyId: String, digestB64: String): String =
        C14nWriter()
            .start("ds:SignedInfo", namespaces = mapOf("ds" to NS_DS))
            .empty("ds:CanonicalizationMethod", attrs = listOf(attr("Algorithm", ALG_EXC_C14N)))
            .empty("ds:SignatureMethod", attrs = listOf(attr("Algorithm", ALG_RSA_SHA256)))
            .start("ds:Reference", attrs = listOf(attr("URI", "#$bodyId")))
            .start("ds:Transforms")
            .empty("ds:Transform", attrs = listOf(attr("Algorithm", ALG_EXC_C14N)))
            .end()
            .empty("ds:DigestMethod", attrs = listOf(attr("Algorithm", ALG_SHA256)))
            .start("ds:DigestValue").text(digestB64).end()
            .end()
            .end()
            .toString()

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}
