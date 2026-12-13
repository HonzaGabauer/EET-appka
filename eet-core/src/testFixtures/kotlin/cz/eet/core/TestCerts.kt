package cz.eet.core

import java.io.File
import java.nio.file.Files

/** Smyšlené testovací certifikáty vygenerované keytoolem z JDK (sdílené pro testy všech modulů). */
public object TestCerts {
    public const val PASSWORD: String = "testHeslo123"
    public const val EIC: String = "CZ1234567890"

    /** Certifikát s CN=CZ1234567890 (vydavatel = on sám, tj. „produkční“ prostředí). */
    public val p12: ByteArray by lazy { generateP12(EIC, 2048) }

    public val credentials: EetCredentials by lazy { EetCredentials.fromPkcs12(p12, PASSWORD.toCharArray()) }

    /** Certifikát téhož DIČ, ale „vydaný playgroundem“ (vydavatel obsahuje „playground“). */
    public val playground: EetCredentials by lazy {
        EetCredentials.fromPkcs12(generateP12("$EIC, O=playground EETv2 NCA SubCA", 2048), PASSWORD.toCharArray())
    }

    public fun generateP12(cn: String, keySize: Int): ByteArray {
        val dir = Files.createTempDirectory("eet-test").toFile()
        try {
            val ks = File(dir, "test.p12")
            val exe = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
            val keytool = File(File(System.getProperty("java.home"), "bin"), exe)
            val p = ProcessBuilder(
                keytool.absolutePath, "-genkeypair", "-alias", "eet", "-keyalg", "RSA", "-keysize", keySize.toString(),
                "-sigalg", "SHA256withRSA", "-dname", "CN=$cn, C=CZ", "-validity", "365",
                "-storetype", "PKCS12", "-keystore", ks.absolutePath,
                "-storepass", PASSWORD, "-keypass", PASSWORD,
            ).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "keytool selhal: $out" }
            return ks.readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }
}
