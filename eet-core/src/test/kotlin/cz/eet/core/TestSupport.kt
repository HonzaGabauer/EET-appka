package cz.eet.core

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.xml.XMLConstants
import javax.xml.crypto.dsig.XMLSignature
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMValidateContext
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.validation.SchemaFactory

/** Pomůcky pro testy – používají JDK API (javax.xml.crypto, validation), která na Androidu nejsou. */
object TestSupport {
    val repoRoot: File = File(System.getProperty("eet.repoRoot") ?: "..")
    val xsd: File = File(repoRoot, "docs/spec/EETXMLSchema.xsd")
    val specDir: File = File(repoRoot, "docs/spec")

    const val TEST_PASSWORD = TestCerts.PASSWORD
    const val TEST_EIC = TestCerts.EIC

    val generatedP12: ByteArray get() = TestCerts.p12
    val generatedCredentials: EetCredentials get() = TestCerts.credentials

    /**
     * Veřejné testovací certifikáty playgroundu (CA_EET-Playground-*.p12) ze složky v proměnné
     * EET_TEST_CERTS_DIR, jinak z `certs/` v kořeni repa (je v .gitignore). Heslo
     * z EET_TEST_CERTS_PASSWORD nebo ze souboru password_pokladni_cert_playground.txt v téže
     * složce. Když nic není, je seznam prázdný a testy se přeskočí.
     */
    val playgroundCerts: List<Pair<String, EetCredentials>> by lazy {
        val dir = System.getenv("EET_TEST_CERTS_DIR")?.let(::File) ?: File(repoRoot, "certs")
        if (!dir.isDirectory) return@lazy emptyList()
        val password = System.getenv("EET_TEST_CERTS_PASSWORD")
            ?: File(dir, "password_pokladni_cert_playground.txt").takeIf { it.exists() }?.readText()?.trim()
            ?: return@lazy emptyList()
        dir.listFiles { f -> f.name.startsWith("CA_EET-Playground-") && f.name.endsWith(".p12") }
            .orEmpty()
            .sortedBy { it.name }
            .map { it.name to EetCredentials.fromPkcs12(it.readBytes(), password.toCharArray()) }
    }

    fun parse(xml: String): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))

    class VerifyResult(val valid: Boolean, val referenceValid: Boolean, val canonicalBody: String?, val certificate: X509Certificate)

    /**
     * Nezávislé ověření podpisu implementací XML-DSig z JDK (Apache Santuario uvnitř JDK).
     * Veřejný klíč bere z BinarySecurityToken ve zprávě, ne z našich objektů.
     */
    fun verifyWithJdk(xml: String): VerifyResult {
        val doc = parse(xml)
        val wsu = EetMessageBuilder.NS_WSU
        val all = doc.getElementsByTagNameNS("*", "*")
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            if (el.hasAttributeNS(wsu, "Id")) el.setIdAttributeNS(wsu, "Id", true)
        }
        val bst = doc.getElementsByTagNameNS(EetMessageBuilder.NS_WSSE, "BinarySecurityToken").item(0) as Element
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(Base64.getMimeDecoder().decode(bst.textContent))) as X509Certificate
        val sigEl = doc.getElementsByTagNameNS(XMLSignature.XMLNS, "Signature").item(0)
        val ctx = DOMValidateContext(cert.publicKey, sigEl)
        ctx.setProperty("javax.xml.crypto.dsig.cacheReference", true)
        val signature = XMLSignatureFactory.getInstance("DOM").unmarshalXMLSignature(ctx)
        val valid = signature.validate(ctx)
        val ref = signature.signedInfo.references.single() as javax.xml.crypto.dsig.Reference
        val refValid = ref.validate(ctx)
        val c14n = ref.digestInputStream?.readBytes()?.toString(Charsets.UTF_8)
        return VerifyResult(valid, refValid, c14n, cert)
    }

    /** Validace elementu Trzba ze zprávy proti EETXMLSchema.xsd z docs/spec. */
    fun validateTrzbaAgainstXsd(xml: String) {
        val trzba = parse(xml).getElementsByTagNameNS(EetMessageBuilder.NS_EET, "Trzba").item(0)
            ?: error("Zpráva neobsahuje Trzba")
        validateAgainstXsd(trzba)
    }

    fun validateAgainstXsd(node: org.w3c.dom.Node) {
        val schema = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(xsd)
        schema.newValidator().validate(DOMSource(node))
    }
}
