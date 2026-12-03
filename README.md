# EET appka

Bezplatná open source aplikace pro evidenci tržeb EET 2.0 (licence GPL-3.0). Zadání a principy
jsou v [CLAUDE.md](CLAUDE.md), specifikace Finanční správy v [docs/spec](docs/spec).

## Moduly

| Modul | Co obsahuje |
| --- | --- |
| `eet-core` | Sdílený JVM kód (Android i desktop): sestavení datové zprávy, exc-c14n kanonická podoba `soap:Body`, podpis XML-DSig ve WS-Security (RSA-SHA256, SHA-256, BinarySecurityToken), načtení `.p12`, parser odpovědi. Bez závislostí, jen `java.security`, `java.time`, `javax.xml.parsers`. |
| `eet-data` | Sdílená databáze (SQLDelight, SQL kompatibilní se SQLite 3.18 z Androidu 8) a fronta odesílání: subjekty, tržby, pořadová čísla, storno, denní součty, opakování při -1 a výpadku sítě, lhůty 24/48 h. Odesílání přes Ktor (engine dodá platforma). |
| `app` | Android appka (minSdk 26, Jetpack Compose, Material 3): Pokladna, Tržby, Nastavení, Subjekt a certifikát. Certifikáty šifrované klíčem z Android Keystore, fronta na pozadí přes WorkManager, HTTP přes Ktor + OkHttp. |
| `eet-cli` | Konzolový spouštěč pro ruční test spojení: podepíše a pošle zprávu, vypíše odpověď. Jen JVM, Ktor s enginem z JDK. |

## Test spojení s EET (konzole)

Pošle ověřovací zprávu (`overeni="true"`, nic se neeviduje). Bez voleb použije první
`certs/CA_EET-Playground-*.p12` a heslo z `certs/password_pokladni_cert_playground.txt`.
Prostředí (playground / produkce) se určí podle vydavatele certifikátu. Úspěch je `Kód: 0`.

```powershell
.\gradlew.bat :eet-cli:run -q
```

Další volby vypíše `--napoveda`: vlastní certifikát, DIČ, částka, `--xml` pro výpis zpráv,
`--evidovat` pro testovací tržbu s POK (jen na playgroundu) a `--fronta`, která tržbu pošle celou
cestou jako appka, tedy přes databázi a frontu odesílání:

```powershell
.\gradlew.bat :eet-cli:run -q --args="--napoveda"
```

## Android appka

Potřeba je Android SDK (platforma 36, build-tools 36.0.0). Cestu k SDK čte Gradle z
`local.properties` (`sdk.dir=…`, soubor je v `.gitignore`) nebo z proměnné `ANDROID_HOME`.

```powershell
.\gradlew.bat :app:assembleDebug
```

APK je pak v `appuild\outputspk\debugpp-debug.apk`. Na telefon ho nainstaluješ přes USB
(zapnuté ladění USB):

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-toolsdb.exe" install -r appuild\outputspk\debugpp-debug.apk
```

## Build a testy

Potřeba je JDK 17+. Gradle si stáhne wrapper.

```powershell
.\gradlew.bat test
```

Testy `eet-core` ověřují podpis nezávislou implementací XML-DSig z JDK (`javax.xml.crypto.dsig`), validují
zprávy proti `docs/spec/EETXMLSchema.xsd` a používají smyšlený certifikát, který si vygenerují
keytoolem. Testy `eet-data` běží nad SQLite v paměti s falešnou bránou EET (opakování, zámek
proti dvojímu odeslání, storno, součty, lhůty) a Ktor `MockEngine`.

Volitelně se podpis ověří i veřejnými testovacími certifikáty playgroundu
(`CA_EET-Playground-*.p12` z balíčku *CAEET_Playground_2026* na eet.gov.cz). Stačí je dát do
složky `certs/` v kořeni repa. Ta je v `.gitignore`, takže se necommitne. Jinou složku lze nastavit
proměnnou prostředí:

```powershell
$env:EET_TEST_CERTS_DIR = "C:\cesta\k\certs"; .\gradlew.bat :eet-core:test
```

Heslo se čte z `EET_TEST_CERTS_PASSWORD`, nebo ze souboru `password_pokladni_cert_playground.txt`
v téže složce.

## Použití `eet-core`

```kotlin
val creds = EetCredentials.fromPkcs12(p12Bytes, heslo)
val trzba = Trzba(
    eicPopl = "CZ1234567890", idJednotky = 1, idPokl = "1", poradCis = "2027/1",
    datTrzby = EetFormat.dateTime(Instant.now()), // ulož a při opakování posílej stejný řetězec
    celkTrzbaHalere = 25_000,                     // 250.00 Kč
)
val zprava = EetMessageBuilder.build(trzba, creds, prvniZaslani = true, overeni = true)
// POST zprava.bytes na EetEnvironment.PLAYGROUND.endpoint,
// hlavičky Content-Type: EetEnvironment.CONTENT_TYPE, SOAPAction: EetEnvironment.SOAP_ACTION
val odpoved = EetResponseParser.parse(responseText)
when (odpoved.vysledek) { /* POTVRZENO, OVERENO, OPAKOVAT, ODMITNUTO */ }
```

## Použití `eet-data`

```kotlin
val db = EetDatabase(driver)                  // AndroidSqliteDriver / JdbcSqliteDriver
val pokladna = Pokladna(db)
val fronta = EetFronta(db, KtorEetTransport(httpClient), certifikatProvider)

val t = pokladna.evidovat(subjektId, 25_000, ZpusobPlatby.HOTOVE) // uloží do fronty, přidělí porad_cis
fronta.odeslat(t.id)                          // hned po „Evidovat tržbu“ → ODESLANO / CEKA / CHYBA
fronta.zpracovat()                            // worker na pozadí (WorkManager)
pokladna.stavFronty()                         // počet čekajících, varování po 24 h, lhůta 48 h
```
