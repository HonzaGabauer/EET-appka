# Google Play – podklady a postup

## Zbývající úkoly před vydáním

- [ ] **GitHub:** založit veřejný repozitář a nahrát kód (GPL-3.0 vyžaduje dostupný zdrojový
      kód). Před prvním pushem zkontrolovat identitu v commitech (`git log --format="%an <%ae>"`);
      kdo nechce zveřejnit e-mail, nastaví GitHub *noreply* adresu a commity přepíše. Odkaz na
      repozitář doplnit do zásad ochrany soukromí a do popisu v obchodě. Zásady jde zveřejnit
      přes GitHub Pages (veřejná URL pro Play Console).
- [ ] Účet vývojáře v Play Console (poplatek, ověření totožnosti).
- [ ] Upload key + `keystore.properties` (postup níže).
- [ ] Doplnit hranaté závorky v `zasady-ochrany-soukromi.md` (kontakt, datum, odkaz na repozitář)
      a zveřejnit.
- [ ] OAuth klient pro Google Drive (README v kořeni repa) – pro debug i pro podpisový klíč Play;
      pak ověřit zálohu na Drive naostro.
- [ ] Otestovat skutečný certifikát z DIS+ (zatím jen playground).
- [ ] Uzavřený test (12 testerů, 14 dní) spustit nejpozději **5. 1. 2027**.

Soubory v této složce:

| Soubor | K čemu |
| --- | --- |
| `ikona-512.png` | Ikona aplikace (512×512) |
| `banner-1024x500.png` | Hlavní obrázek (feature graphic) |
| `snimek-1..4.png` | Snímky z telefonu (1080×2160): Pokladna, Tržby, QR platba, Nastavení |
| `zasady-ochrany-soukromi.md` | Zásady ochrany osobních údajů. Doplňte hranaté závorky a zveřejněte je na veřejné URL |
| `Grafika.java` | Generátor ikony a banneru (`javac Grafika.java && java Grafika <výstupní složka>`) |

Snímky jsou z testovacího prostředí (playground, smyšlený subjekt).

## Texty do obchodu (Hlavní záznam v obchodu, čeština)

**Název (max 30):** EET pokladna

**Krátký popis (max 80):**
Evidence tržeb EET 2.0 zdarma: částka, platba, odeslat. Bez reklam, bez účtu.

**Úplný popis (max 4000):**

> EET pokladna je jednoduchá aplikace pro evidenci tržeb EET 2.0 pro drobné podnikatele.
> Je zdarma, bez reklam a bez registrace. Zdrojový kód je otevřený (licence GPL-3.0).
>
> Jak to funguje: zadáte částku, vyberete Hotově, Karta nebo QR a stisknete Evidovat tržbu.
> Hned vidíte, jestli byla tržba odeslána. Bez internetu se tržba uloží a aplikace ji pošle
> sama, jakmile se spojení obnoví. Upozorní vás, když se blíží 48hodinová lhůta.
>
> Co umí:
> • odeslání tržby na Finanční správu podepsané vaším certifikátem EET (.p12),
> • QR platba (QR Platba / SPAYD) na váš účet, tržba se zaeviduje po zaplacení,
> • přehled tržeb po dnech se součty za hotovost, kartu a QR,
> • storno tržby (podržením v přehledu),
> • více podnikatelů nebo provozoven v jedné aplikaci,
> • export pro účetní do CSV (otevře Excel),
> • šifrovaná záloha do souboru nebo na váš Google Drive, včetně certifikátů,
> • tmavý režim, běží i na starších telefonech (Android 8 a novější).
>
> Soukromí: aplikace nemá server ani účet. Data zůstávají v telefonu, ven jdou jen na
> Finanční správu a do zálohy, kterou si sami zapnete; záloha je zašifrovaná vaším heslem.
>
> Ověření nastavení: tlačítko „Otestovat nastavení“ pošle ověřovací zprávu, která se neeviduje.
>
> Tato aplikace není oficiální aplikací Finanční správy ČR. Používá veřejné rozhraní EET 2.0.

**Kategorie:** Firmy (Business) · **Štítky:** pokladna, účetnictví · **Kontakt:** e-mail vývojáře

## Obsah aplikace (App content) – doporučené odpovědi

Ověřte je proti aktuální nápovědě Play Console; formuláře se mění.

- **Zásady ochrany soukromí:** URL zveřejněného `zasady-ochrany-soukromi.md`.
- **Reklamy:** neobsahuje.
- **Přístup do aplikace:** všechny funkce bez omezení. Bez certifikátu se tržba neodešle; pro
  kontrolu Googlem stačí, že jde aplikaci otevřít a projít. Případně přiložte pokyny
  „Pokladna funguje po přidání subjektu s certifikátem z playgroundu EET (veřejné testovací
  certifikáty na eet.gov.cz)“.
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
   poplatek, ověření totožnosti). U osobních účtů založených po listopadu 2023 musí před
   vydáním do produkce běžet **uzavřený test s alespoň 12 testery 14 dní v kuse**. Kvůli lhůtě
   EET (1. 2. 2027) ho spustit nejpozději **5. 1. 2027**.
2. **`applicationId`** je `cz.gabauer.eetpokladna` (v `app/build.gradle.kts`). Po prvním nahrání
   už nejde změnit a váže se na něj OAuth klient pro Google Drive.
3. **Upload key** (jednou; soubor ani hesla nikdy do repa – `certs/` je v `.gitignore`):

   ```powershell
   keytool -genkeypair -v -keystore certs\upload-eet.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=EET pokladna"
   ```

   Zkopírujte `keystore.properties.example` na `keystore.properties` a vyplňte hesla. Klíč a
   hesla si zálohujte mimo počítač. Při ztrátě jde upload key v Play Console resetovat, ale
   trvá to.
4. **Sestavení:** `.\gradlew.bat :app:bundleRelease` → `app\build\outputs\bundle\release\app-release.aab`.
   Bez `keystore.properties` se podepíše debug klíčem a Play soubor odmítne. Před každým dalším
   nahráním zvyšte `versionCode` (a `versionName`) v `app/build.gradle.kts`.
5. **Play Console → Vytvořit aplikaci:** název „EET pokladna“, aplikace, zdarma. Vyplnit
   *Obsah aplikace* a *Hlavní záznam v obchodu* podle textů výše a nahrát grafiku z této složky.
6. **Podepisování aplikací Google Play** (Play App Signing) nechat zapnuté. Pak v *Integrita
   aplikace* zkopírovat SHA-1 *klíče pro podepisování aplikací* a přidat ho jako druhého Android
   OAuth klienta pro Google Drive (viz README v kořeni repa).
7. **Testování → Uzavřené testování → Vytvořit track:** testery přidat seznamem e-mailů (nebo
   Google Skupinou), země Česko, nahrát AAB, poznámky k verzi, odeslat ke kontrole. Testerům
   poslat odkaz pro přihlášení k testu; musí se přihlásit a appku si nainstalovat z Play.
   Do počtu 12 se počítají jen testeři, kteří zůstanou přihlášení celých 14 dní.
8. Po 14 dnech: *Přehled → Požádat o přístup do produkce* (dotazník o průběhu testu).
