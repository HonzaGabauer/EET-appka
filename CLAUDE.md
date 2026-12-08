# EET appka – kontext projektu

Bezplatná open source appka pro evidenci tržeb (EET 2.0, Česko) pro drobné podnikatele,
hlavně klienty účetní kanceláře. Ostrý provoz EET 2.0: **1. 2. 2027** (zákon účinný od 1. 1. 2027).

## Principy
- Zdarma navždy, bez reklam, licence **GPL-3.0**.
- **Bez serveru a bez účtu.** Data zůstávají v zařízení; ven jen na finanční správu a do
  zálohy na Google Drive (pokud ji uživatel zapne).
- Úplně základní UX: částka → způsob platby → odeslat.
- Běží na levném telefonu: **Android 8+ (minSdk 26)**, certifikované zařízení s Google službami.
- Tmavý režim: řídí se systémem, v Nastavení jde vynutit Světlý/Tmavý.
- UI česky.

## Technologie
- **Kotlin Multiplatform + Compose Multiplatform.** Nejdřív Android, desktop (Windows, JVM) později.
- Ktor (síť), SQLDelight (SQLite), WorkManager (fronta na Androidu).
- Podpis zpráv patří do sdíleného **JVM** source setu (Android i desktop jsou JVM) přes `java.security`.
- Platformně specifické: uložení certifikátu (Android Keystore / úložiště Windows), sdílení
  souborů, výběr souboru .p12.

## EET 2.0 – rozhraní (popis datového rozhraní v1.0, 2. 6. 2026)
Dokumentace, WSDL a XSD: https://eet.gov.cz → Dokumenty ke stažení. **Stáhni je do `docs/spec/`
a řiď se jimi; tohle je jen shrnutí.**
- SOAP 1.1 přes HTTPS (TLS 1.2+, HTTP/1.1), synchronní požadavek/odpověď.
- XML v UTF-8; hodnoty polí jen ASCII 9, 10, 13, 32–126. Zpráva vč. obálky max **12 kB**.
- Namespace `http://fs.gov.cz/eet/schema/v4`; `<tns:Trzba>` = `<tns:Hlavicka>` + `<tns:Data>`.
- **Podpis:** XML Signature ve WS-Security, podepisuje se **jen `soap:Body`**, žádné další hlavičky
  (Timestamp, WS-Addressing). Exclusive C14N, SHA-256, RSA-SHA256. Certifikát
  v `BinarySecurityToken`. XML generujeme sami → kanonickou podobu Body lze sestavit
  deterministicky a podepsat ručně, bez těžké knihovny na XML podpis.
- Hlavička: `uuid_zpravy` (UUID v4, **nové při každém odeslání i opakování**), `dat_odesl`,
  `prvni_zaslani`, volitelně `overeni`.
- Data: `eic_popl` (`^CZ[0-9]{8,10}$`, musí sedět s certifikátem), `id_jednotky`, `id_pokl`,
  `porad_cis`, `dat_trzby`, `celk_trzba` (přesně 2 des. místa, např. `250.00`);
  volitelně `eic_poverujiciho`, `povereni_vice_popl`, `urceno_cerp_zuct`, `cerp_zuct`.
- Identita tržby = `eic_popl|id_jednotky|id_pokl|porad_cis|dat_trzby|celk_trzba`; opakované
  odeslání se stejnými hodnotami = totéž, ne duplicita.
- `porad_cis` musí být unikátní v rámci (`eic_popl`, `id_jednotky`, `id_pokl`, den `dat_trzby`).
- `overeni="true"` = ověřovací režim (nic se neeviduje, kód 0 = OK) → tlačítko
  „Otestovat nastavení“.
- Úspěch: `<tns:Potvrzeni pok="...">` (POK `uuid-xx`; Playground končí `-ff`, odpověď má `test="true"`).
- Chyby `<tns:Chyba kod>`: **-1 dočasná chyba → poslat znovu později**; 2 kódování, 3 schéma,
  4 podpis, 6 EIČ, 7 velikost, 8 technická/datová chyba. Varování `<tns:Varovani kod_varov>`
  1, 2, 4, 5, 6, 7 – tržba je přijata.
- **Lhůta pro dodatečné odeslání po výpadku: 48 hodin.** Appka varuje po 24 h.
- Storno = nový záznam se **zápornou částkou**, původní se nemění.
- Certifikát: .p12 (PKCS#12) z DIS+ / portálu EET, zdarma, počet neomezen.
- Playground (testovací prostředí) od 1. 7. 2026; adresy endpointů zveřejňuje GFŘ zvlášť –
  najdi je v dokumentech na eet.gov.cz.

## Funkce MVP
1. Klávesnice s částkou + volba Hotově / Karta / QR + „Evidovat tržbu“ (výsledek ihned:
   odesláno / čeká). Způsob platby se do EET neposílá, jen se ukládá.
2. QR platba (SPAYD) z IBANu subjektu, zpráva = pořadové číslo; eviduje se po potvrzení „Zaplaceno“.
3. Přehled tržeb po dnech, součet za den (hotově/karta/QR), filtr subjektu, stav
   (odesláno/čeká/chyba), storno podržením.
4. Export za subjekt a období: CSV, později XML pro konkrétní účetní program (zatím neznámý).
5. Offline fronta: opakování na pozadí při -1 a síťové chybě, počítadlo čekajících; ostatní
   chyby ukázat uživateli.
6. Více subjektů v jedné appce (DIČ, certifikát, evidenční jednotka, označení pokladny, IBAN,
   vlastní řada pořadových čísel); přepínač na hlavní obrazovce.
7. Záloha na Google Drive (appDataFolder, scope `drive.appdata`): šifrovaná DB **včetně
   certifikátů zašifrovaných heslem uživatele**; ručně + denně; obnova všeho najednou.

Mimo MVP: účtenka na vyžádání (PDF, později BT tisk), desktop, iOS.

## Datový model
- `subjekt`: id, nazev, dic, id_jednotky, id_pokl, cert_alias, cert_platnost_do, iban,
  dalsi_porad_cis
- `trzba`: id, subjekt_id, porad_cis, dat_trzby, castka, zpusob_platby, stav
  (CEKA/ODESLANO/CHYBA), pok, pocet_pokusu, posledni_chyba

## Obrazovky (wireframy)
Pokladna · QR platba · Přehled tržeb · Subjekt a certifikát · Nastavení (vzhled, subjekty,
export, záloha). Spodní navigace: Pokladna / Tržby / Nastavení.

## Postup
1. **Modul `eet-core` (sdílený, JVM):** builder zprávy, kanonizace + podpis, parser odpovědi.
   Testy: podpis ověřený testovacím certifikátem, validace proti XSD, limit 12 kB.
2. Odeslání na Playground v ověřovacím režimu.
3. Databáze + fronta.
4. Android UI podle wireframů.
5. Export, QR, záloha.
6. Vydání na Google Play (účet organizace – povinný test 12 testerů × 14 dní se nevztahuje;
   krátký test s klienty) s rezervou před **1. 2. 2027**.

## Pravidla
- Nikdy necommitovat certifikáty, hesla ani .p12 (patří do `.gitignore`).
- Testovací data jen smyšlená (DIČ typu CZ1234567890).
