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
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.eet.data.CertifikatProvider
import cz.eet.data.EetFronta
import cz.eet.data.EetSpojeni
import cz.eet.data.KtorEetTransport
import cz.eet.data.Pokladna
import cz.eet.data.ZpusobPlatby
import cz.eet.data.db.EetDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.runBlocking
import java.io.File
import java.math.BigDecimal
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
  --fronta                 jako --evidovat, ale přes databázi (v paměti) a frontu odesílání jako v appce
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
    val fronta: Boolean,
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
            "--evidovat", "--fronta", "--xml" -> prepinace += a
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
        evidovat = "--evidovat" in prepinace || "--fronta" in prepinace,
        fronta = "--fronta" in prepinace,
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

    val client = HttpClient(Java) {
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            requestTimeoutMillis = 10_000
        }
    }
    val transport = KtorEetTransport(client)
    if (v.fronta) {
        pustitFrontu(v, creds, transport)
        return
    }

    val start = System.nanoTime()
    val spojeni = runBlocking { transport.odeslat(prostredi, zprava) }
    val ms = (System.nanoTime() - start) / 1_000_000
    val response = when (spojeni) {
        is EetSpojeni.Selhalo -> {
            println("\nSpojení selhalo: ${spojeni.popis}")
            println("Výsledek:    OPAKOVAT (síťová chyba – tržba by zůstala ve frontě)")
            exitProcess(1)
        }
        is EetSpojeni.Odpoved -> spojeni
    }
    println("\nHTTP:        ${response.httpStatus} za $ms ms")
    response.transakceId?.let { println("Transakce:   $it") }
    if (v.xml) println("\n--- přijato ---\n${response.telo}\n")

    val odpoved = EetResponseParser.parse(response.telo)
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

/** Celá cesta jako v appce: subjekt a tržba v DB (v paměti), odeslání frontou, výpis stavu. */
private fun pustitFrontu(v: Volby, creds: EetCredentials, transport: KtorEetTransport) {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    EetDatabase.Schema.create(driver)
    val db = EetDatabase(driver)
    val pokladna = Pokladna(db)
    val subjektId = pokladna.pridatSubjekt("Test", v.dic ?: creds.eic!!, v.jednotka, v.pokladna)
    val trzba = pokladna.evidovat(subjektId, EetFormat.halere(v.castka), ZpusobPlatby.HOTOVE)
    println("\nFronta:      tržba #${trzba.id}, pořadové číslo ${trzba.porad_cis}, stav ${trzba.stav}")

    val po = runBlocking { EetFronta(db, transport, CertifikatProvider { creds }).odeslat(trzba.id) }!!
    println("Po odeslání: stav ${po.stav}, pokusů ${po.pocet_pokusu}")
    po.pok?.let { println("POK:         $it${if (po.pok_test == 1L) "  (testovací, neplatné potvrzení)" else ""}") }
    po.posledni_chyba?.let { println("Chyba:       $it") }
    po.varovani?.let { println("Varování:    ${it.replace("\n", "; ")}") }
    println("Ve frontě:   ${pokladna.stavFronty().cekajicich}")
    exitProcess(if (po.stav == "ODESLANO") 0 else 1)
}
