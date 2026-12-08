# Zásady ochrany osobních údajů – EET pokladna

Platné od: [datum zveřejnění] · Provozovatel aplikace: [jméno / firma vývojáře, kontaktní e-mail]

EET pokladna je bezplatná open source aplikace (GPL-3.0) pro evidenci tržeb podle zákona
o evidenci tržeb (EET 2.0). **Není to oficiální aplikace Finanční správy ČR.** Aplikace nemá
server ani uživatelské účty a vývojář k vašim datům nemá přístup.

## Jaká data aplikace zpracovává

- **Údaje o podnikateli (subjektu):** název, DIČ, označení provozovny a pokladny, IBAN.
- **Certifikát pro EET** (soubor .p12) a jeho heslo.
- **Tržby:** pořadové číslo, datum a čas, částka, způsob platby, stav odeslání, potvrzovací kód Finanční správy (POK).
- **Nastavení aplikace** (vzhled, heslo zálohy).

Aplikace nesbírá polohu, kontakty, identifikátory zařízení ani analytická data a nezobrazuje reklamy.

## Kde data jsou a kam se posílají

1. **V telefonu.** Všechna data se ukládají jen v zařízení. Certifikáty a heslo zálohy jsou
   šifrované klíčem z Android Keystore. Systémová záloha Androidu je vypnutá.
2. **Finanční správa ČR.** Při evidenci tržby aplikace posílá datovou zprávu (DIČ, provozovna,
   pokladna, pořadové číslo, datum, částka) podepsanou vaším certifikátem na rozhraní EET 2.0
   Finanční správy. Ukládá ji tím, že to vyžaduje zákon. Způsob platby se neposílá.
   Přenos je šifrovaný (HTTPS/TLS).
3. **Google Drive – jen pokud zálohu zapnete.** Záloha se ukládá do skryté složky aplikace ve
   vašem Google Drive (oprávnění `drive.appdata`; aplikace nevidí vaše ostatní soubory). Před
   nahráním je celá záloha zašifrovaná vaším heslem zálohy (AES-256-GCM), takže ji bez hesla
   nepřečte nikdo – ani Google, ani vývojář.
4. **Export a sdílení.** Export CSV nebo soubor zálohy se pošle jen tam, kam ho sami pošlete
   (e-mail, úložiště…).

Údaje nikomu neprodáváme ani nepředáváme pro reklamu.

## Jak dlouho a jak data smazat

Data jsou v telefonu, dokud je nesmažete. Odinstalací aplikace (nebo *Nastavení Androidu →
Aplikace → EET pokladna → Úložiště → Vymazat data*) se smaže vše v telefonu. Zálohu na Google
Drive smažete v Google Drive: *Nastavení → Spravovat aplikace → EET pokladna → Smazat skrytá
data aplikace*. Data přijatá Finanční správou spravuje Finanční správa podle zákona.

Zákon o evidenci tržeb ukládá podnikateli povinnosti k evidenci; za uchování svých záznamů
odpovídá uživatel (doporučujeme zapnout zálohu).

## Kontakt

Dotazy k ochraně údajů: [kontaktní e-mail]. Zdrojový kód aplikace je veřejný: https://github.com/HonzaGabauer/EET-appka.
