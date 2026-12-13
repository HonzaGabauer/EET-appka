# Google Play – podklady a postup

## Zbývající úkoly před vydáním

- [x] **GitHub:** https://github.com/HonzaGabauer/EET-appka (veřejné, GPL-3.0). Commity mají
      GitHub *noreply* e-mail (nastavený v `git config` tohoto repa). Odkaz je v popisu
      v obchodě i v appce (Nastavení → O aplikaci).
- [x] Účet vývojáře v Play Console – **organizace (s.r.o.)**, ne osobní účet.
- [x] Upload key + `keystore.properties` (postup níže).
- [x] Zásady ochrany soukromí zveřejněné na https://gabauer.cz/soukromi.html (účinné od
      7. 12. 2026). Odkaz je v appce (Nastavení → O aplikaci); do Play Console patří tatáž URL.
- [x] OAuth klient pro Google Drive pro debug klíč; záloha i obnova ověřené na skutečném
      telefonu (13. 12. 2026).
- [x] Druhý Android OAuth klient „EET Appka - Google Play“ se SHA-1 klíče pro podepisování
      z Play (4A:E8:37:EF:…:4E:69), založený 13. 12. 2026.
- [x] Třetí Android OAuth klient pro postkvantový podpisový klíč z Play (2B:48:C9:6D:…:72:FF).
      Play Console má dva klíče pro podepisování (klasický a postkvantový beta); zaregistrovat oba.
- [x] Čtvrtý Android OAuth klient „EET Appka - Google Play (skutecny podpis CF58)“ se SHA-1
      CF:58:46:0C:84:24:57:42:D0:31:1B:10:70:38:AA:D2:38:5A:9F:7D. Tímhle klíčem je appka
      z Play na telefonu skutečně podepsaná (v3, řetěz rotace klíčů), i když ho Play Console
      neukazuje. Bez něj záloha hlásí „Přístup ke Google Drive nebyl povolen“
      (logcat: `UNREGISTERED_ON_API_CONSOLE`). Ověření: stáhnout APK z telefonu
      (`adb shell pm path cz.gabauer.eetpokladna`, `adb pull`) a
      `apksigner verify --print-certs` → SHA-1 musí být mezi registrovanými klienty.
- [x] Skutečný certifikát z DIS+ se načte (EIČ, platnost). Odeslání naostro až po spuštění
      produkčního EET (1. 1. 2027) – pak hned „Otestovat nastavení“.
- [x] Interní test 1.0.1 a 1.0.2 (záloha, obnova, číslo účtu → IBAN ověřené na telefonech).
      Povinný test 12 testerů × 14 dní se na účet organizace nevztahuje.
- [x] Deklarace Inzertní ID = Ne (v manifestu není `AD_ID`).
- [x] Produkce: jen Česko; vydání 3 (1.0.2) odeslané Googlu ke kontrole 13. 12. 2026
      (řízené publikování vypnuté → po schválení se publikuje samo).
- [ ] Po schválení: ověřit záznam na Google Play a instalaci z produkce.

Soubory v této složce:

| Soubor | K čemu |
| --- | --- |
| `ikona-512.png` | Ikona aplikace (512×512) |
| `banner-1024x500.png` | Hlavní obrázek (feature graphic) |
| `snimek-1..5.png` | Snímky z telefonu (1080×2160): odeslaná tržba, rozpis účtu podle DPH, přehled tržeb se souhrnem DPH, QR platba, Nastavení |
| `Grafika.java` | Generátor ikony a banneru (`javac Grafika.java && java Grafika <výstupní složka>`) |

Snímky jsou z testovacího prostředí (playground, smyšlený subjekt).

## Texty do obchodu (Hlavní záznam v obchodu, čeština)

**Název (max 30):** EET Appka

**Krátký popis (max 80):**
Evidence tržeb EET 2.0 zdarma: částka, platba, odeslat. Bez reklam, bez účtu.

**Úplný popis (max 4000):**

> EET Appka je jednoduchá aplikace pro evidenci tržeb EET 2.0 pro drobné podnikatele.
> Je zdarma, bez reklam a bez registrace. Zdrojový kód je otevřený (licence GPL-3.0):
> https://github.com/HonzaGabauer/EET-appka
>
> Jak to funguje: zadáte částku, vyberete Hotově, Karta nebo QR a stisknete Evidovat tržbu.
> Hned vidíte, jestli byla tržba odeslána. Bez internetu se tržba uloží a aplikace ji pošle
> sama, jakmile se spojení obnoví.
>
> Co umí:
> • odeslání tržby na Finanční správu podepsané vaším certifikátem EET (.p12),
> • plátci DPH: rozpis účtu podle sazeb (např. jídlo 12 % a pivo 21 %), denní souhrn
>   základu a daně, sloupce DPH v exportu pro účetní,
> • upozornění v telefonu, když tržba čeká přes 24 hodin, když ji Finanční správa odmítne
>   nebo když vám brzy vyprší certifikát – i při zavřené aplikaci,
> • QR platba (QR Platba / SPAYD) na váš účet, tržba se zaeviduje po zaplacení,
> • přehled tržeb po dnech se součty za hotovost, kartu a QR,
> • storno tržby (podržením v přehledu),
> • více podnikatelů nebo provozoven v jedné aplikaci, každá s vlastní řadou čísel;
>   kdo nebere karty, tomu pokladna kartu nenabízí,
> • export pro účetní do CSV (otevře Excel),
> • šifrovaná záloha do souboru nebo na váš Google Drive, včetně certifikátů,
> • tmavý režim, běží i na starších telefonech (Android 8 a novější).
>
> Soukromí: aplikace nemá server ani účet. Data zůstávají v telefonu, ven jdou jen na
> Finanční správu a do zálohy, kterou si sami zapnete; záloha je zašifrovaná vaším heslem.
>
> Ověření nastavení: tlačítko „Otestovat nastavení“ pošle ověřovací zprávu, která se neeviduje.
> Bez certifikátu si aplikaci vyzkoušíte v ukázkovém režimu – ukázkové tržby se nikam neposílají.
>
> Tato aplikace není oficiální aplikací Finanční správy ČR. Používá veřejné rozhraní EET 2.0.
> Za evidenci tržeb ze zákona odpovídá podnikatel – aplikace vás proto upozorní na každou
> tržbu, která se neodeslala.

**Poznámky k verzi 1.0.3 (max 500):**

```
<cs-CZ>
Spolehlivější záloha a obnova: na Google Disku zůstává 7 posledních záloh, při obnově si vyberete kterou. Obnova vás upozorní, co by se smazalo, a nepustí vás dál, dokud nejsou odeslané všechny tržby. Opravy odesílání do EET a QR plateb.
</cs-CZ>
```

**Poznámky k verzi 1.0.2 (max 500):**

```
<cs-CZ>
Pro QR platby stačí u subjektu zadat číslo účtu (např. 19-2000145399/0800), IBAN se spočítá sám.
</cs-CZ>
```

**Poznámky k verzi 1.0.1 (max 500):**

```
<cs-CZ>
První verze: evidence tržeb EET 2.0 (hotově, kartou, QR platba), rozpis podle sazeb DPH,
přehled tržeb a export pro účetní, offline fronta s upozorněním na lhůtu 48 hodin,
šifrovaná záloha, ukázkový režim bez certifikátu. Zdarma, bez reklam, open source.
</cs-CZ>
```

**Kategorie:** Firmy (Business) · **Štítky:** pokladna, účetnictví · **Kontakt:** e-mail vývojáře

## Obsah aplikace (App content) – doporučené odpovědi

Ověřte je proti aktuální nápovědě Play Console; formuláře se mění.

- **Zásady ochrany soukromí:** https://gabauer.cz/soukromi.html
- **Status obchodníka:** Ano (s.r.o.). **Smluvní podmínky:** https://gabauer.cz/podminky.html
- **Reklamy:** neobsahuje.
- **Přístup do aplikace:** všechny funkce bez omezení. Pro kontrolu Googlem případně přiložte
  pokyn „Na úvodní obrazovce klepněte na Vyzkoušet bez certifikátu – ukázkový subjekt projde
  celou pokladnu, nic se neodesílá.“
- **Hodnocení obsahu:** kategorie *Užitečné nástroje / produktivita*; žádné násilí, sex,
  hazard ani uživatelský obsah → nejnižší hodnocení (PEGI 3).
- **Cílová skupina:** 18+ (podnikatelé); aplikace necílí na děti.
- **Zpravodajská aplikace:** ne. **Aplikace pro covid-19:** ne. **Státní aplikace:** ne
  (není vydaná státem ani jeho jménem).
- **Finanční funkce (Financial features):** žádná z uvedených (nejde o banku, půjčky, platby,
  kryptoměny). QR platba jen zobrazí platební údaje pro bankovní aplikaci zákazníka.
- **Bezpečnost dat (Data safety):**
  - Shromažďuje data: **Ano**. Všechna data jsou šifrovaná při přenosu: **Ano**.
    Lze požádat o smazání: aplikace nemá účet, data smaže odinstalace a záloha jde smazat
    v Google Drive (uvedeno v zásadách).
  - *Finanční údaje → Jiné finanční údaje* (tržby: částka, čas, DIČ): shromažďováno, nesdíleno
    (předání Finanční správě je zákonná povinnost, která je výjimkou ze „sdílení“), povinné,
    účel *Funkčnost aplikace*. Ze zařízení odchází i v šifrované záloze na Google Drive
    (volitelné, zahájené uživatelem).
  - *Osobní údaje → Jiné údaje* (název a DIČ podnikatele, IBAN): stejně jako výše.
  - Poloha, kontakty, identifikátory zařízení, analytika: **ne**.

## Postup: podpis, nahrání a uzavřený test

1. **Účet vývojáře** na [play.google.com/console](https://play.google.com/console) (jednorázový
   poplatek, ověření organizace). Povinný uzavřený test (12 testerů, 14 dní) platí jen pro
   **osobní** účty založené po listopadu 2023; appka je vydaná na účtu organizace (s.r.o.),
   takže ho nepotřebuje. Krátký test před vydáním je i tak rozumný. Kontrola aplikace Googlem
   u nové appky může trvat i několik dní – vydat s rezervou před 1. 2. 2027.
2. **`applicationId`** je `cz.gabauer.eetpokladna` (v `app/build.gradle.kts`). Po prvním nahrání
   už nejde změnit a váže se na něj OAuth klient pro Google Drive.
3. **Upload key** (jednou; soubor ani hesla nikdy do repa – `certs/` je v `.gitignore`):

   ```powershell
   keytool -genkeypair -v -keystore certs\upload-eet.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=EET Appka"
   ```

   Zkopírujte `keystore.properties.example` na `keystore.properties` a vyplňte hesla. Klíč a
   hesla si zálohujte mimo počítač. Při ztrátě jde upload key v Play Console resetovat, ale
   trvá to.
4. **Sestavení:** `.\gradlew.bat :app:bundleRelease` → `app\build\outputs\bundle\release\app-release.aab`.
   Bez `keystore.properties` se podepíše debug klíčem a Play soubor odmítne. Před každým dalším
   nahráním zvyšte `versionCode` (a `versionName`) v `app/build.gradle.kts`.
5. **Play Console → Vytvořit aplikaci:** název „EET Appka“, aplikace, zdarma. Vyplnit
   *Obsah aplikace* a *Hlavní záznam v obchodu* podle textů výše a nahrát grafiku z této složky.
6. **Podepisování aplikací Google Play** (Play App Signing) nechat zapnuté. Pak v *Integrita
   aplikace* zkopírovat SHA-1 *klíče pro podepisování aplikací* a přidat ho jako druhého Android
   OAuth klienta pro Google Drive (viz [docs/VYVOJ.md](../VYVOJ.md)).
7. **Testování → Uzavřené testování → Vytvořit track:** testery přidat seznamem e-mailů (nebo
   Google Skupinou), země Česko, nahrát AAB, poznámky k verzi, odeslat ke kontrole. Testerům
   poslat odkaz pro přihlášení k testu; musí se přihlásit a appku si nainstalovat z Play.
   (Pro účet organizace stačí i *Interní testování* – bez kontroly Googlem, hned k dispozici.)
8. **Produkce:** *Produkce → Vytvořit novou verzi* → přidat AAB z knihovny (stejný, co byl
   v testu), poznámky k verzi, země Česko, odeslat ke kontrole. (Žádost o přístup do produkce
   po 14denním testu se týká jen osobních účtů.)
