# EET Appka

Jednoduchá pokladna pro **evidenci tržeb EET 2.0** v telefonu s Androidem. Pro drobné
podnikatele: zadáte částku, vyberete způsob platby a tržba odejde Finanční správě.

- **Zdarma navždy**, bez reklam, open source ([GPL-3.0](LICENSE)).
- **Bez registrace a bez našeho serveru.** Data zůstávají v telefonu. Ven jdou jen tržby
  na Finanční správu a záloha na váš Google Disk, pokud si ji zapnete.
- Funguje i **bez internetu**: tržby počkají ve frontě a odešlou se samy.
- Běží i na levném telefonu (Android 8 a novější).

EET 2.0 platí od 1. 1. 2027, povinná evidence začíná **1. 2. 2027**.

<p>
  <img src="docs/play/snimek-2.png" width="200" alt="Pokladna – zadání částky">
  <img src="docs/play/snimek-1.png" width="200" alt="Tržba odeslaná na EET">
  <img src="docs/play/snimek-4.png" width="200" alt="QR platba">
  <img src="docs/play/snimek-3.png" width="200" alt="Přehled tržeb za den">
  <img src="docs/play/snimek-5.png" width="200" alt="Nastavení">
</p>

<sub>Snímky jsou z testovacího prostředí Finanční správy se smyšlenými údaji.</sub>

## Instalace

Appka bude na [Google Play](https://play.google.com/store/apps/details?id=cz.gabauer.eetpokladna)
(zatím prochází kontrolou Googlu). Stačí ji nainstalovat, účet ani registrace nejsou potřeba.

## Co budete potřebovat

1. **DIČ** podnikatele.
2. **Číslo evidenční jednotky** (provozovny). Přidělí vám ho Finanční správa v DIS+ / MOJE daně.
3. **Certifikát EET** – soubor `.p12` a jeho heslo. Vydává se zdarma v DIS+ / na portálu EET,
   kolik jich potřebujete. Stáhněte si ho do telefonu (např. do složky Stažené).
4. Číslo bankovního účtu, pokud chcete přijímat **QR platby** (nepovinné).

Nemáte certifikát ještě v ruce? Na úvodní obrazovce zvolte **Vyzkoušet bez certifikátu**.
Appka založí ukázkový subjekt, na kterém si vše vyzkoušíte. Jeho tržby se nikam neposílají.
Až přidáte skutečný subjekt, ukázku smažete v Nastavení → Ukázka → **Smazat ukázku**.

## První nastavení

1. **Nastavení → Přidat subjekt.** Vyplňte název, DIČ, číslo evidenční jednotky a označení
   pokladny (libovolné, např. `1`). Pro QR platby zadejte číslo účtu, např. `19-2000145399/0800`;
   IBAN se spočítá sám. Pak **Uložit**.
2. **Nahrát certifikát (.p12)** – vyberte soubor a zadejte heslo k certifikátu. Appka ukáže,
   pro koho je vydaný a do kdy platí.
3. **Otestovat nastavení** – appka pošle Finanční správě zkušební zprávu (nic se neeviduje).
   Když projde, je všechno připravené.
4. Volitelně: **Plátce DPH** (tržby se rozepíšou podle sazeb pro účetní) a **Přijímá platební
   karty** (když ne, pokladna nenabízí kartu).

Podnikatelů (subjektů) můžete mít v jedné appce víc, každý má svůj certifikát a svou řadu
pořadových čísel. Přepínáte mezi nimi nahoře na Pokladně.

## Každodenní používání

### Evidence tržby

1. Na **Pokladně** naťukejte částku.
2. Vyberte **Hotově**, **Karta** nebo **QR**.
3. Klepněte na **Evidovat**. Hned uvidíte výsledek:
   - **Odesláno** – tržba je zaevidovaná, appka ukáže pořadové číslo a kód POK.
   - **Čeká** – není internet nebo EET neodpovídá. Tržba se odešle sama, jakmile to půjde.
   - **Chyba** – Finanční správa tržbu odmítla. Appka napíše proč.

Plátci DPH s více sazbami mohou účet rozepsat: částka → sazba → **Přidat** → další částka →
**Evidovat**.

### QR platba

Po volbě **QR** appka ukáže QR kód pro platbu z bankovní aplikace zákazníka. Zpráva pro
příjemce je pořadové číslo tržby. Tržba se zaeviduje až po klepnutí na **Zaplaceno**.

### Přehled tržeb a storno

Na kartě **Tržby** vidíte tržby po dnech, součet za den (hotově / karta / QR) a u plátců DPH
i rozpis podle sazeb. Šipkami nahoře listujete mezi dny.

Chybnou tržbu **stornujete podržením prstu** na řádku. Storno je nová tržba se zápornou
částkou, původní zůstává beze změny (tak to vyžaduje zákon).

### Když nejde internet

Tržby se uloží a odešlou samy, jakmile bude spojení. Na odeslání je ze zákona **48 hodin**.
Appka vás upozorní na Pokladně i notifikací v telefonu, když tržby čekají déle než 24 hodin,
když je Finanční správa odmítla nebo když končí platnost certifikátu.

## Export pro účetní

**Nastavení → Export pro účetní → Exportovat CSV.** Vyberte subjekt a období a soubor pošlete
e-mailem nebo uložte na Disk. Otevře ho Excel i účetní programy. U plátců DPH obsahuje
základ a daň pro každou sazbu.

## Záloha

**Nastavení → Záloha.** Záloha obsahuje tržby, subjekty i certifikáty a je zašifrovaná
**heslem zálohy**, které si zvolíte. Bez něj ji nikdo nepřečte, ani Google, ale ani vy:
heslo nejde obnovit, poznamenejte si ho.

- **Zálohovat teď** nebo **Denně zálohovat na Google Drive** – uloží se do skryté složky appky
  na vašem Google Disku.
- **Do souboru** – záloha kamkoli (Stažené, USB, e-mail…).
- Na novém telefonu: **Obnovit z Google Drive** nebo **Obnovit ze souboru** a zadejte heslo zálohy.
  Na Google Drive zůstává posledních 7 záloh z každého telefonu, při obnově si vyberete kterou.
  Obnova data ze zálohy sloučí s tím, co už v telefonu je – tržby z telefonu se nesmažou, ani ty
  zaevidované po záloze. Nastavení subjektů bude podle zálohy; předchozí stav si appka pro jistotu
  uloží a vrátíte ho tlačítkem **Obnovit pojistku**.

## Časté otázky

**Kde vezmu certifikát?** V DIS+ (daňový portál Finanční správy) nebo na portálu EET. Je zdarma
a můžete si jich vydat víc, třeba pro každý telefon jeden.

**Posílá se do EET způsob platby nebo DPH?** Ne. EET 2.0 dostává jen celkovou částku. Způsob
platby a rozpis DPH si appka ukládá jen pro vás a pro účetní.

**Co když ztratím telefon?** Data obnovíte ze zálohy na novém telefonu. Bez zálohy jsou
tržby pořád u Finanční správy, ale přehled a export v appce budou prázdné.

**Kdo vidí moje data?** Jen vy. Appka nemá žádný vlastní server. Podrobnosti jsou v
[zásadách ochrany soukromí](https://gabauer.cz/soukromi.html).

## Chyby a nápady

Pište do [Issues](https://github.com/HonzaGabauer/EET-appka/issues) na GitHubu.

## Pro vývojáře

Jak appku sestavit, otestovat a jak je udělaná uvnitř, je v [docs/VYVOJ.md](docs/VYVOJ.md).
