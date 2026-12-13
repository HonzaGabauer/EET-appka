# EET Appka – poznámky pro vývojáře

Návod pro uživatele je v [README](../README.md). Zadání a principy jsou v [CLAUDE.md](../CLAUDE.md),
specifikace Finanční správy v [docs/spec](spec), podklady pro Google Play v [docs/play](play/README.md).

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

APK je pak v `app\build\outputs\apk\debug\app-debug.apk`. Na telefon ho nainstaluješ přes USB
(zapnuté ladění USB):

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r app\build\outputs\apk\debug\app-debug.apk
```

Release (zmenšený R8, ~2 MB) pro Google Play: `.\gradlew.bat :app:bundleRelease`. Podepisuje
se upload klíčem z `keystore.properties` (vzor `keystore.properties.example`, soubor je v
`.gitignore`). Bez něj se podepíše debug klíčem, takže jde jen vyzkoušet. Texty do obchodu, grafika,
zásady ochrany soukromí a postup uzavřeného testu jsou v [docs/play](play/README.md), včetně seznamu zbývajících úkolů (GitHub, Play Console, OAuth…).

### Upozornění na neodeslané tržby

- **Na Pokladně** pruh s nejzávažnějším problémem: vypršelý certifikát, tržby odmítnuté
  Finanční správou (klepnutím na přehled tržeb), neodeslané přes 48 h / 24 h, chybějící nebo
  brzy vypršující certifikát. Na malém displeji jednořádkový.
- **Notifikace v telefonu**, i když je appka zavřená: hodinová kontrola (WorkManager, bez
  podmínky sítě – právě bez internetu hrozí lhůta) upozorní na tržby čekající přes 24 h a 48 h,
  na odmítnuté tržby a na certifikát 30 a 7 dní před vypršením a po něm. Každý problém jen
  jednou; po otevření appky notifikace zmizí. Na Androidu 13+ si appka o oprávnění řekne po
  přidání prvního subjektu; vypnuté notifikace ukazuje Nastavení.

### Ukázka a odstranění subjektu

- **Vyzkoušet bez certifikátu** (úvodní obrazovka): založí subjekt „Ukázka“. Jeho tržby dostanou
  stav `UKAZKA` – nikam se neposílají, nemají POK, nejsou ve frontě, v přehledu „Vše“ ani v exportu.
  Certifikát ukázka mít nemůže. Po přidání prvního skutečného subjektu se pokladna přepne na něj.
- **Odstranit subjekt** (obrazovka subjektu, dole): smaže subjekt, jeho tržby i certifikát.
  Dokud má neodeslané nebo odmítnuté tržby, smazat nejde (propadla by lhůta 48 h).

### DPH, export, QR platba a záloha

- **DPH** (subjekt → Plátce DPH): do EET 2.0 se DPH neposílá – zpráva zná jen celkovou částku.
  U plátce se tržba ukládá s rozpisem podle sazeb (sazby jdou nastavit, první je výchozí, např.
  „12, 21“ pro hospodu). S jednou sazbou se nic nemění; s více sazbami jde na pokladně účet
  rozepsat: částka → sazba → „Přidat“ → další částka → „Evidovat“. Storno nese zrcadlový
  rozpis. Daň se počítá z ceny včetně DPH (cena × sazba / (100 + sazba), na haléře).
  Přehled tržeb ukazuje pod denními součty souhrn po sazbách (cena, základ, DPH); daň se sčítá
  po tržbách, takže sedí se součtem řádků exportu.
- **Export CSV** (Nastavení → Export pro účetní): subjekt + období; UTF-8 s BOM, středník,
  desetinná čárka – otevře ho český Excel. Sdílí se přes systémové menu (e-mail, Drive…).
  U plátce DPH má sloupce „Základ X %“ a „DPH X %“ pro každou sazbu v období.
- **QR platba**: u subjektu vyplňte číslo účtu (např. `19-2000145399/0800`) nebo IBAN; IBAN se z čísla účtu spočítá a kontroluje se. Při volbě QR se
  ukáže kód SPAYD (QR Platba); zpráva i variabilní symbol = pořadové číslo tržby. Tržba se
  eviduje až po „Zaplaceno“.
- **Záloha** (Nastavení → Záloha): databáze + certifikáty (.p12 i jejich hesla) zašifrované
  heslem zálohy (PBKDF2-HMAC-SHA256 210 000×, AES-256-GCM). Heslo zálohy je v telefonu
  uložené zašifrované klíčem z Android Keystore, aby šla denní záloha bez uživatele.
  - do souboru (systémový výběr – Stažené, USB, Drive…) a obnova ze souboru,
  - na Google Drive do skryté složky appky (`appDataFolder`, scope `drive.appdata`), ručně
    i denně (WorkManager, jen se sítí).

  **Obnova slučuje:** data ze zálohy se spojí s tím, co už je v telefonu, a nic z telefonu se
  neztratí (`ZalohaDb.sloucit`):
  - subjekt se páruje podle DIČ + evidenční jednotky + pokladny; nespárovaný (založený po záloze)
    se přidá i s certifikátem. U spárovaného platí nastavení ze zálohy, certifikát zůstane ten
    s delší platností (obnovený certifikát z telefonu se neztratí);
  - tržba se páruje podle identity. U shody platí pokročilejší stav (odeslaná > odmítnutá >
    čekající) a vyšší počet pokusů – odeslaná se znovu neposílá, opakování má `prvni_zaslani="false"`.
    Tržby, které v záloze nejsou (i neodeslané), se přidají; storna se přepojí na nová id;
  - dvě *různé* tržby se stejným pořadovým číslem u téhož subjektu (záloha z jiného telefonu se
    stejnou řadou) → obnova se odmítne a nic se nezmění.

  Postup (`ZalohaDb.obnovitVse`, `ZalohaSluzba.obnovit`):
  1. celá záloha se ověří dřív, než se cokoli změní: verze, tabulky, každý certifikát jde otevřít
     svým heslem;
  2. potvrzovací dialog ukáže, kolik tržeb z telefonu v záloze není (zůstanou), a subjekty, kterým
     bude chybět certifikát (po obnově jsou bez certifikátu, ne s odkazem na chybějící soubor);
  3. současná data se pro jistotu uloží do pojistky `files/zaloha-pred-obnovou.bin` (zašifrovaná
     heslem obnovované zálohy) – tlačítko „Obnovit pojistku“; i ta se slučuje;
  4. certifikáty ze zálohy se uloží vedle stávajících, záloha se vloží a sloučí v jedné transakci a
     teprve pak se smažou certifikáty, na které nic neodkazuje. Při chybě se přidané certifikáty
     smažou a databáze zůstane beze změny. Vytvoření a obnova zálohy neběží souběžně; výsledek
     odeslání, který dorazí až po obnově, se zapíše jen k téže tržbě (stejné id i identita).

  Pořadová čísla se nesmí opakovat:
  - když telefon tutéž pokladnu se stejnou řadou zná, řada pokračuje vyšším z obou čísel,
  - jinak (nový telefon, přeinstalace) začne nová řada `Z<rrMMddHHmmss>-1`, protože starší
    záloha neví, která čísla mezitím odešla z jiného zařízení. Uživatel to uvidí v hlášce po obnově.
    Variabilní symbol QR platby se pak neuvádí (musí být jen číslice), číslo je ve zprávě pro příjemce.

  Záloha, ve které chybí certifikát některého subjektu (soubor nejde přečíst), se nahraje, ale
  hlásí se jako neúplná (Nastavení i hláška). Když denní záloha 3 dny neprojde, přijde notifikace.
  **Historie na Drive:** každá záloha je nový soubor `eet-zaloha.bin` s popisem zařízení
  (`description`) a náhodným id instalace (`appProperties.zarizeni`). Po úspěšném nahrání se smažou
  nejstarší zálohy *téhož zařízení* nad 7 (`DriveZaloha.HISTORIE`); když nahrání selže, nic se
  nesmaže, a když selže mazání, dočistí se příště. Dva telefony na jednom účtu si zálohy nemažou.
  Starý přepisovaný soubor z verzí ≤ 1.0.2 (bez id zařízení) zůstane a jde obnovit. Při obnově se
  ukáže seznam záloh (datum, zařízení, velikost).

### Fronta odesílání – pravidla

- Tržba nese údaje z doby evidence (DIČ, jednotka, pokladna, číslo, datum, částka) a s nimi se posílá
  při každém pokusu. Certifikát, jehož DIČ (CN) nesedí s `eic_popl` tržby, ji nepodepíše – tržba
  skončí jako odmítnutá s vysvětlením (EET by ji jinak přijala jen s varováním 1). Výměna certifikátu
  téhož DIČ (třeba po vypršení) funguje bez omezení.
- Odpověď s jiným `uuid_zpravy` než odeslaná zpráva se nebere a pokus se zopakuje. Když uuid
  v odpovědi chybí, nejde to ověřit a odpověď se přijme.
- POK končící `-ff` nebo `test="true"` je testovací. Na playgroundu se uloží s příznakem; z produkce
  (podle vydavatele certifikátu) to není platné potvrzení → tržba je odmítnutá a uživatel ji pošle znovu.
- Ztracená odpověď (server tržbu přijal, klient se to nedozvěděl): tržba zůstane čekat a další pokus
  pošle stejná data s `prvni_zaslani="false"` – podle identity tržby je to totéž, ne nová tržba.
  *Nejasné ze specifikace:* zda EET při opakovaném zaslání vrátí původní POK, nebo nový.
- Pověření (`eic_poverujiciho`) appka nepodporuje – posílá vždy jen za DIČ subjektu.
- QR platba: „Zaplaceno“ jde jen s platným QR kódem a tržba dostane přesně to pořadové číslo,
  které je ve zprávě pro příjemce (jinak se neuloží). Připsání peněz appka neověřuje.
- Evidence na pokladně: částka se smaže až po uložení tržby; když uložení selže („Neuloženo“),
  zůstane na displeji. Pruh s lhůtami 24/48 h se přepočítává každou minutu i bez změny dat.

#### Google Drive – registrace OAuth klienta (jednou, udělá vlastník projektu)

Bez ní skončí přihlášení chybou „10: Caller not whitelisted to call Authorization APIs“.

1. [Google Cloud Console](https://console.cloud.google.com/) → nový projekt (např. „EET Appka“).
2. *APIs & Services → Library* → zapnout **Google Drive API**.
3. *Google Auth Platform → Branding / Audience*: typ **External**, název appky, kontaktní
   e-mail; *Data access*: scope `https://www.googleapis.com/auth/drive.appdata`. V režimu
   *Testing* přidejte testery do *Test users*; pro veřejné vydání *Publish app*
   (`drive.appdata` nepatří mezi citlivé scopy).
4. *Clients → Create client → Android*:
   - Package name: `cz.gabauer.eetpokladna`,
   - SHA-1 podpisového certifikátu. Pro debug build:

     ```powershell
     keytool -list -v -alias androiddebugkey -keystore "$env:USERPROFILE\.android\debug.keystore" -storepass android
     ```

     Pro Google Play přidejte druhého Android klienta se SHA-1 z *Play Console → App integrity
     → App signing key certificate*.
5. Do kódu se nic nevkládá – Google Play services klienta najdou podle balíčku a SHA-1.
   Na telefonu musí být přihlášený účet Google.
6. Zálohu testujte na skutečném telefonu nebo v emulátoru s Obchodem Play. Obrazy emulátoru
   „Google APIs“ mají zastaralé Google Play services, které se neaktualizují – tam chyba 10
   trvá, i když je v Google Cloud všechno správně.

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
