package cz.eet.cli

import cz.eet.core.EetCertificateException
import cz.eet.core.EetCredentials
import cz.eet.core.EetEnvironment
import cz.eet.core.EetFormat
import cz.eet.core.EetMessageBuilder
import cz.eet.core.EetOdpoved
import cz.eet.core.EetResponseParser
import cz.eet.core.EetValidationException
import cz.eet.core.EetVysledek
import cz.eet.core.Trzba
import java.io.File
import java.math.BigDecimal
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

private const val NAPOVEDA = """
Pošle datovou zprávu EET 2.0 a vypíše odpověď. Výchozí je ověřovací režim (overeni="true"):
nic se neeviduje, úspěch = kód 0.

Použití:  .\gradlew.bat :eet-cli:run --args="[volby]"

Volby:
  --cert <soubor.p12>      certifikát (výchozí: první certs/CA_EET-Playground-*.p12)
  --heslo <heslo>          heslo k certifikátu
  --heslo-soubor <soubor>  heslo ze souboru (výchozí: certs/password_pokladni_cert_playground.txt)
  --dic <CZ…>              DIČ poplatníka (výchozí: z certifikátu)
  --jednotka <číslo>       číslo evidenční jednotky (výchozí 24)
  --pokladna <id>          označení pokladny (výchozí TEST)
  --castka <Kč>            celková částka, např. 250 nebo 99.90 (výchozí 1.00)
  --evidovat               poslat ostrou tržbu místo ověření – povoleno JEN na playgroundu (POK končí -ff)
  --xml                    vypsat odeslanou a přijatou zprávu
  --napoveda               tato nápověda

Prostředí (playground / produkce) se určí podle vydavatele certifikátu.
"""

private class Volby(
    val cert: File?,
    val heslo: String?,
    val hesloSoubor: File?,
    val dic: String?,
    val jednotka: Int,
    val pokladna: String,
    val castka: BigDecimal,
    val evidovat: Boolean,
    val xml: Boolean,
)

private fun chyba(zprava: String): Nothing {
    System.err.println("Chyba: $zprava")
    exitProcess(2)
}

private fun nactiVolby(args: Array<String>): Volby {
    val m = HashMap<String, String>()
    val prepinace = HashSet<String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        when (a) {
            "--napoveda", "--help", "-h" -> { println(NAPOVEDA.trimIndent()); exitProcess(0) }
            "--evidovat", "--xml" -> prepinace += a
            "--cert", "--heslo", "--heslo-soubor", "--dic", "--jednotka", "--pokladna", "--castka" -> {
                m[a] = args.getOrNull(i + 1) ?: chyba("u $a chybí hodnota")
                i++
            }
            else -> chyba("neznámá volba $a (viz --napoveda)")
        }
        i++
    }
    return Volby(
        cert = m["--cert"]?.let(::File),
        heslo = m["--heslo"],
        hesloSoubor = m["--heslo-soubor"]?.let(::File),
        dic = m["--dic"],
        jednotka = m["--jednotka"]?.let { it.toIntOrNull() ?: chyba("--jednotka musí být číslo") } ?: 24,
        pokladna = m["--pokladna"] ?: "TEST",
        castka = m["--castka"]?.replace(',', '.')?.let { it.toBigDecimalOrNull() ?: chyba("neplatná částka $it") }
            ?: BigDecimal("1.00"),
        evidovat = "--evidovat" in prepinace,
        xml = "--xml" in prepinace,
    )
}

private fun vychoziCert(): File =
    File("certs").listFiles { f -> f.name.startsWith("CA_EET-Playground-") && f.name.endsWith(".p12") }
        ?.minByOrNull { it.name }
        ?: chyba("nenašel jsem certs/CA_EET-Playground-*.p12 – zadejte --cert")

fun main(args: Array<String>) {
    val v = nactiVolby(args)
    val certFile = v.cert ?: vychoziCert()
    if (!certFile.isFile) chyba("soubor ${certFile.path} neexistuje")
    val heslo = v.heslo
        ?: (v.hesloSoubor ?: File(certFile.parentFile ?: File("."), "password_pokladni_cert_playground.txt"))
            .takeIf { it.isFile }?.readText()?.trim()
        ?: chyba("chybí heslo k certifikátu (--heslo nebo --heslo-soubor)")

    val creds = try {
        EetCredentials.fromPkcs12(certFile.readBytes(), heslo.toCharArray())
    } catch (e: EetCertificateException) {
        chyba(e.message ?: "certifikát nejde otevřít")
    }
    val prostredi = creds.environment
    if (v.evidovat && prostredi != EetEnvironment.PLAYGROUND) {
        chyba("--evidovat je povolené jen s testovacím certifikátem playgroundu, ne v produkci")
    }
    val overeni = !v.evidovat
    val dic = v.dic ?: creds.eic ?: chyba("certifikát neobsahuje DIČ v CN – zadejte --dic")

    println("Certifikát:  ${certFile.name}")
    println("  DIČ:       ${creds.eic ?: "?"}")
    println("  vydavatel: ${creds.issuer}")
    println("  platnost:  ${creds.validFrom} – ${creds.validTo}")
    if (creds.validTo.isBefore(Instant.now())) println("  POZOR: certifikát už neplatí")
    println("Prostředí:   ${prostredi.name.lowercase()} (${prostredi.endpoint})")
    println("Režim:       ${if (overeni) "ověřovací (nic se neeviduje)" else "evidence tržby na playgroundu"}")

    val trzba = try {
        Trzba(
            eicPopl = dic,
            idJednotky = v.jednotka,
            idPokl = v.pokladna,
            poradCis = "TEST-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")),
            datTrzby = EetFormat.dateTime(Instant.now()),
            celkTrzbaHalere = EetFormat.halere(v.castka),
        ).also { it.validate() }
    } catch (e: EetValidationException) {
        chyba(e.message ?: "neplatná data")
    }
    val zprava = try {
        EetMessageBuilder.build(trzba, creds, prvniZaslani = true, overeni = overeni)
    } catch (e: EetValidationException) {
        chyba(e.message ?: "zprávu nejde sestavit")
    }
    println("Tržba:       ${trzba.identita}")
    println("Zpráva:      uuid ${zprava.uuidZpravy}, ${zprava.bytes.size} B")
    if (v.xml) println("\n--- odesláno ---\n${zprava.xml}\n")

    val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5))
        .build()
    val request = HttpRequest.newBuilder(java.net.URI(prostredi.endpoint))
        .timeout(Duration.ofSeconds(10))
        .header("Content-Type", EetEnvironment.CONTENT_TYPE)
        .header("SOAPAction", EetEnvironment.SOAP_ACTION)
        .POST(HttpRequest.BodyPublishers.ofByteArray(zprava.bytes))
        .build()

    val start = System.nanoTime()
    val response = try {
        client.send(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
    } catch (e: Exception) {
        println("\nSpojení selhalo: ${e.javaClass.simpleName}: ${e.message}")
        println("Výsledek:    OPAKOVAT (síťová chyba – tržba by zůstala ve frontě)")
        exitProcess(1)
    }
    val ms = (System.nanoTime() - start) / 1_000_000
    println("\nHTTP:        ${response.statusCode()} za $ms ms")
    response.headers().firstValue("X-Global-Transaction-Id").ifPresent { println("Transakce:   $it") }
    if (v.xml) println("\n--- přijato ---\n${response.body()}\n")

    val odpoved = EetResponseParser.parse(response.body())
    when (odpoved) {
        is EetOdpoved.Potvrzeni -> {
            println("POK:         ${odpoved.pok}${if (odpoved.test) "  (testovací, neplatné potvrzení)" else ""}")
            odpoved.datPrij?.let { println("Přijato:     $it") }
        }
        is EetOdpoved.Chyba -> {
            println("Kód:         ${odpoved.kod} – ${odpoved.text}")
            if (odpoved.kod == 4) {
                println("             (neplatný podpis: certifikát nepatří k prostředí, nebo je poškozený)")
            }
        }
        is EetOdpoved.Neplatna -> println("Odpověď:     ${odpoved.duvod}")
    }
    for (w in odpoved.varovani) println("Varování ${w.kod}:  ${w.text}")
    println("Výsledek:    ${odpoved.vysledek}")

    exitProcess(if (odpoved.vysledek == EetVysledek.POTVRZENO || odpoved.vysledek == EetVysledek.OVERENO) 0 else 1)
}
