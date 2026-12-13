package cz.eet.data

import cz.eet.core.EetCertificateException
import cz.eet.core.EetEnvironment
import cz.eet.core.EetZprava
import cz.eet.core.TestCerts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EetFrontaTest {
    private val clock = TestClock(Instant.parse("2027-02-01T09:15:30Z"))
    private val dbADriver = novaDbSDriverem()
    private val db = dbADriver.first
    private val driver = dbADriver.second
    private val pokladna = Pokladna(db, clock)
    private val subjekt = pokladna.pridatSubjekt("Holičství", TestCerts.EIC, 24, "POKL1")

    /** Falešná brána: vrací naskriptované odpovědi a pamatuje si odeslané zprávy. */
    private class FalesnaBrana(vararg odpovedi: EetSpojeni) : EetTransport {
        val fronta = ArrayDeque(odpovedi.toList())
        val odeslane = mutableListOf<Pair<EetEnvironment, EetZprava>>()
        var cekej: CompletableDeferred<Unit>? = null

        override suspend fun odeslat(prostredi: EetEnvironment, zprava: EetZprava): EetSpojeni {
            odeslane += prostredi to zprava
            cekej?.await()
            return when (val r = fronta.removeFirst()) {
                is EetSpojeni.Odpoved -> r.copy(telo = r.telo.replace(Odpovedi.UUID, zprava.uuidZpravy.toString()))
                else -> r
            }
        }
    }

    private fun ok(telo: String) = EetSpojeni.Odpoved(200, telo, "abc")

    private fun fronta(brana: EetTransport, certifikaty: CertifikatProvider = CertifikatProvider { TestCerts.credentials }) =
        EetFronta(db, brana, certifikaty, clock, Dispatchers.Unconfined)

    @Test
    fun `ukazkova trzba se nikdy neposle`() = runTest {
        val brana = FalesnaBrana() // jakékoli odeslání by spadlo (prázdná fronta odpovědí)
        val u = pokladna.pridatUkazku()
        val t = pokladna.evidovat(u, 25_000, ZpusobPlatby.HOTOVE)
        val f = fronta(brana)
        assertEquals(StavTrzby.UKAZKA, f.odeslat(t.id)!!.stavTrzby)
        assertEquals(0, f.zpracovat().odeslano)
        assertTrue(brana.odeslane.isEmpty())
    }

    @Test
    fun `uspesne odeslani ulozi POK`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.potvrzeni(test = false, pok = "987a6be5-6af5-44f3-b4fc-987654321000-02")))
        val t = pokladna.evidovat(subjekt, 25_000, ZpusobPlatby.HOTOVE)

        val po = fronta(brana).odeslat(t.id)!!
        assertEquals(StavTrzby.ODESLANO, po.stavTrzby)
        assertEquals("987a6be5-6af5-44f3-b4fc-987654321000-02", po.pok)
        assertEquals(0L, po.pok_test)
        assertEquals(1L, po.pocet_pokusu)
        assertNull(po.posledni_chyba)

        val (prostredi, zprava) = brana.odeslane.single()
        assertEquals(EetEnvironment.PRODUCTION, prostredi) // podle vydavatele certifikátu
        assertContains(zprava.xml, "prvni_zaslani=\"true\"")
        assertContains(zprava.xml, "porad_cis=\"1\"")
        assertContains(zprava.xml, "celk_trzba=\"250.00\"")
        assertTrue("overeni" !in zprava.xml)
        assertEquals(0L, pokladna.stavFronty().cekajicich)
    }

    @Test
    fun `testovaci POK a varovani se ulozi`() = runTest {
        val varovani = """<eet:Varovani kod_varov="1">EIC poplatnika v datove zprave se neshoduje s EIC v certifikatu</eet:Varovani>"""
        val brana = FalesnaBrana(ok(Odpovedi.potvrzeni(pok = "d2da4752-a254-4dc1-a3f7-986a62bcf217-ff", test = true, varovani = varovani)))
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.KARTA)
        val po = fronta(brana) { TestCerts.playground }.odeslat(t.id)!!
        assertEquals(StavTrzby.ODESLANO, po.stavTrzby)
        assertEquals(EetEnvironment.PLAYGROUND, brana.odeslane.single().first)
        assertEquals(1L, po.pok_test)
        assertEquals("1: EIC poplatnika v datove zprave se neshoduje s EIC v certifikatu", po.varovani)
    }

    @Test
    fun `docasna chyba -1 pak opakovani se stejnymi udaji a novym uuid`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.chyba(-1, "Docasna technicka chyba")), ok(Odpovedi.potvrzeni()))
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 25_000, ZpusobPlatby.HOTOVE)

        val po1 = f.odeslat(t.id)!!
        assertEquals(StavTrzby.CEKA, po1.stavTrzby)
        assertEquals(1L, po1.pocet_pokusu)
        assertEquals(-1L, po1.posledni_kod)
        assertContains(po1.posledni_chyba!!, "kód -1")
        assertEquals(clock.millis() + Duration.ofMinutes(1).toMillis(), po1.pristi_pokus_ms)

        // Před uplynutím odstupu se nic neposílá.
        assertEquals(SouhrnFronty(0, 0, 0, 0), f.zpracovat())
        assertEquals(1, brana.odeslane.size)

        clock.posun(Duration.ofMinutes(1))
        assertEquals(SouhrnFronty(1, 0, 0, 0), f.zpracovat())
        val po2 = pokladna.trzba(t.id)!!
        assertEquals(StavTrzby.ODESLANO, po2.stavTrzby)
        assertEquals(2L, po2.pocet_pokusu)

        val (z1, z2) = brana.odeslane.map { it.second }
        assertContains(z1.xml, "prvni_zaslani=\"true\"")
        assertContains(z2.xml, "prvni_zaslani=\"false\"")
        assertNotEquals(z1.uuidZpravy, z2.uuidZpravy)
        val data = Regex("<eet:Data [^>]*>")
        assertEquals(data.find(z1.xml)!!.value, data.find(z2.xml)!!.value) // dat_trzby, porad_cis… beze změny
        assertNotEquals(z1.datOdesl, z2.datOdesl)
    }

    @Test
    fun `sitova chyba a neplatna odpoved zustavaji ve fronte s rostoucim odstupem`() = runTest {
        val brana = FalesnaBrana(
            EetSpojeni.Selhalo("UnknownHostException: pg.trzbyeet.gov.cz"),
            EetSpojeni.Odpoved(503, "<html>Service Unavailable</html>", null),
            EetSpojeni.Selhalo("HttpRequestTimeoutException"),
        )
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)

        f.odeslat(t.id)
        var r = pokladna.trzba(t.id)!!
        assertEquals(StavTrzby.CEKA, r.stavTrzby)
        assertContains(r.posledni_chyba!!, "UnknownHostException")
        assertEquals(clock.millis() + 60_000, r.pristi_pokus_ms)

        clock.posun(Duration.ofMinutes(1))
        f.zpracovat()
        r = pokladna.trzba(t.id)!!
        assertContains(r.posledni_chyba!!, "HTTP 503")
        assertEquals(clock.millis() + 120_000, r.pristi_pokus_ms)

        clock.posun(Duration.ofMinutes(2))
        assertEquals(SouhrnFronty(0, 1, 0, 0), f.zpracovat())
        r = pokladna.trzba(t.id)!!
        assertEquals(3L, r.pocet_pokusu)
        assertEquals(clock.millis() + 300_000, r.pristi_pokus_ms)
    }

    @Test
    fun `trvala chyba jde do stavu CHYBA a po oprave se posle znovu`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.chyba(4, "Neplatny podpis SOAP zpravy")), ok(Odpovedi.potvrzeni()))
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)

        val po = f.odeslat(t.id)!!
        assertEquals(StavTrzby.CHYBA, po.stavTrzby)
        assertEquals(4L, po.posledni_kod)
        assertContains(po.posledni_chyba!!, "podpis")

        clock.posun(Duration.ofHours(2))
        assertEquals(SouhrnFronty(0, 0, 0, 0), f.zpracovat()) // chyby se samy neopakují
        assertEquals(0L, pokladna.stavFronty().cekajicich) // CHYBA se nepočítá mezi čekající
        assertEquals(1L, pokladna.stavFronty().odmitnutych) // ale hlásí se jako odmítnutá
        assertEquals(Pokladna.den(java.time.Instant.ofEpochMilli(po.dat_trzby_ms)), pokladna.stavFronty().odmitnutaOd)

        assertTrue(pokladna.znovuOdeslat(t.id))
        assertEquals(SouhrnFronty(1, 0, 0, 0), f.zpracovat())
        assertContains(brana.odeslane[1].second.xml, "prvni_zaslani=\"false\"")
        assertEquals(0L, pokladna.stavFronty().odmitnutych)
    }

    @Test
    fun `chybejici certifikat je chyba bez odeslani`() = runTest {
        val brana = FalesnaBrana()
        val f = fronta(brana) { throw EetCertificateException("Subjekt nemá nahraný certifikát.") }
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        val po = f.odeslat(t.id)!!
        assertEquals(StavTrzby.CHYBA, po.stavTrzby)
        assertEquals("Certifikát: Subjekt nemá nahraný certifikát.", po.posledni_chyba)
        assertTrue(brana.odeslane.isEmpty())
    }

    @Test
    fun `kod 0 u ostre trzby je chyba`() = runTest {
        val f = fronta(FalesnaBrana(ok(Odpovedi.chyba(0, "overovaci mod"))))
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        assertEquals(StavTrzby.CHYBA, f.odeslat(t.id)!!.stavTrzby)
    }

    @Test
    fun `soubezne odeslani tez trzby se posle jen jednou`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.potvrzeni())).apply { cekej = CompletableDeferred() }
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)

        val prvni = async(start = CoroutineStart.UNDISPATCHED) { f.odeslat(t.id) } // visí v transportu
        val souhrn = f.zpracovat()                       // worker mezitím
        assertEquals(SouhrnFronty(0, 0, 0, 0), souhrn)   // zamčená tržba není na řadě
        val druhy = f.odeslat(t.id)!!
        assertEquals(StavTrzby.CEKA, druhy.stavTrzby)
        assertEquals(1, brana.odeslane.size)

        brana.cekej!!.complete(Unit)
        assertEquals(StavTrzby.ODESLANO, prvni.await()!!.stavTrzby)
        assertEquals(1, brana.odeslane.size)
    }

    @Test
    fun `fronta posila nejstarsi napred`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.potvrzeni()), ok(Odpovedi.potvrzeni()), ok(Odpovedi.potvrzeni()))
        repeat(3) {
            pokladna.evidovat(subjekt, 100L * (it + 1), ZpusobPlatby.HOTOVE)
            clock.posun(Duration.ofSeconds(10))
        }
        assertEquals(SouhrnFronty(3, 0, 0, 0), fronta(brana).zpracovat())
        assertEquals(listOf("1.00", "2.00", "3.00"), brana.odeslane.map { Regex("celk_trzba=\"([^\"]+)\"").find(it.second.xml)!!.groupValues[1] })
    }

    @Test
    fun `overeni nastaveni posle overovaci zpravu a nespotrebuje poradove cislo`() = runTest {
        val brana = FalesnaBrana(
            ok(Odpovedi.chyba(0, "Datovou zpravu evidovane trzby v overovacim modu se podarilo zpracovat")),
            ok(Odpovedi.chyba(4, "Neplatny podpis SOAP zpravy")),
            EetSpojeni.Selhalo("UnknownHostException"),
        )
        val f = fronta(brana)
        val s = pokladna.subjekt(subjekt)!!

        val ok = f.overitNastaveni(s)
        assertTrue(ok.uspech, ok.popis)
        assertEquals(EetEnvironment.PRODUCTION, ok.prostredi)
        val xml = brana.odeslane.single().second.xml
        assertContains(xml, "overeni=\"true\"")
        assertContains(xml, "porad_cis=\"OVERENI\"")
        assertEquals(1L, pokladna.subjekt(subjekt)!!.dalsi_porad_cis)

        val spatne = f.overitNastaveni(s)
        assertEquals(false, spatne.uspech)
        assertContains(spatne.popis, "kód 4")
        assertEquals(false, f.overitNastaveni(s).uspech)

        val bezCert = fronta(FalesnaBrana()) { throw EetCertificateException("Subjekt nemá certifikát.") }.overitNastaveni(s)
        assertEquals(false, bezCert.uspech)
        assertNull(bezCert.prostredi)
    }

    @Test
    fun `overeni upozorni na nesoulad DIC s certifikatem`() = runTest {
        val jiny = pokladna.pridatSubjekt("Jiný", "CZ00000019", 24, "A")
        val r = fronta(FalesnaBrana(ok(Odpovedi.chyba(0, "ok")))).overitNastaveni(pokladna.subjekt(jiny)!!)
        assertTrue(r.uspech)
        assertContains(r.popis, "certifikát je vydaný pro CZ1234567890")
    }

    @Test
    fun `stav fronty rika kdy je dalsi pokus`() = runTest {
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        assertEquals(t.pristi_pokus_ms, pokladna.stavFronty().pristiPokusMs)
        fronta(FalesnaBrana(EetSpojeni.Selhalo("x"))).odeslat(t.id)
        assertEquals(clock.millis() + 60_000, pokladna.stavFronty().pristiPokusMs)
    }

    @Test
    fun `po zmene DIC subjektu se starsi trzba nepodepise certifikatem jineho DIC`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.potvrzeni()))
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        // Uživatel změní DIČ subjektu, ale certifikát zůstane (TestCerts patří k CZ1234567890).
        pokladna.upravitSubjekt(subjekt, "Holičství", "CZ00000019", 24, "POKL1", null, false, Dph.VYCHOZI_SAZBY)
        val nova = pokladna.evidovat(subjekt, 200, ZpusobPlatby.HOTOVE) // eic_popl = CZ00000019
        assertEquals(TestCerts.EIC, pokladna.trzba(t.id)!!.eic_popl) // starší tržba si DIČ nese

        val f = fronta(brana)
        assertEquals(StavTrzby.CHYBA, f.odeslat(nova.id)!!.stavTrzby) // certifikát CZ1234567890 ≠ CZ00000019
        assertContains(pokladna.trzba(nova.id)!!.posledni_chyba!!, "patří k DIČ CZ1234567890")
        assertTrue(brana.odeslane.isEmpty())
        assertEquals(StavTrzby.ODESLANO, f.odeslat(t.id)!!.stavTrzby) // stará tržba sedí s certifikátem
    }

    @Test
    fun `odpoved s jinym uuid se nebere a trzba se posle znovu`() = runTest {
        val brana = FalesnaBrana(
            ok(Odpovedi.potvrzeni(uuid = "123e4567-e89b-42d3-a456-426655440000")),
            ok(Odpovedi.potvrzeni()),
        )
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        val po = f.odeslat(t.id)!!
        assertEquals(StavTrzby.CEKA, po.stavTrzby)
        assertNull(po.pok)
        assertContains(po.posledni_chyba!!, "uuid_zpravy")
        clock.posun(Duration.ofMinutes(1))
        assertEquals(SouhrnFronty(1, 0, 0, 0), f.zpracovat())
        assertContains(brana.odeslane[1].second.xml, "prvni_zaslani=\"false\"")
    }

    @Test
    fun `odpoved bez uuid se prijme`() = runTest {
        val f = fronta(FalesnaBrana(ok(Odpovedi.potvrzeni(uuid = null))))
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        assertEquals(StavTrzby.ODESLANO, f.odeslat(t.id)!!.stavTrzby)
    }

    @Test
    fun `testovaci POK z produkce neni platne potvrzeni`() = runTest {
        val brana = FalesnaBrana(
            ok(Odpovedi.potvrzeni(pok = "d2da4752-a254-4dc1-a3f7-986a62bcf217-ff", test = false)), // -ff bez atributu
            ok(Odpovedi.potvrzeni(pok = "d2da4752-a254-4dc1-a3f7-986a62bcf217-02", test = true)),  // atribut test
        )
        val f = fronta(brana)
        val a = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        val b = pokladna.evidovat(subjekt, 200, ZpusobPlatby.HOTOVE)
        for (t in listOf(a, b)) {
            val po = f.odeslat(t.id)!!
            assertEquals(StavTrzby.CHYBA, po.stavTrzby)
            assertNull(po.pok)
            assertContains(po.posledni_chyba!!, "testovací potvrzení")
        }
    }

    @Test
    fun `ztracena odpoved po prijeti - dalsi pokus posle tutez trzbu`() = runTest {
        // Server tržbu přijal, ale odpověď nedorazila (timeout). Tržba zůstane CEKA a další pokus
        // pošle stejná data s prvni_zaslani=false – podle identity tržby to EET nepovažuje za novou.
        val brana = FalesnaBrana(EetSpojeni.Selhalo("SocketTimeoutException"), ok(Odpovedi.potvrzeni()))
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        assertEquals(StavTrzby.CEKA, f.odeslat(t.id)!!.stavTrzby)
        clock.posun(Duration.ofMinutes(1))
        f.zpracovat()
        assertEquals(StavTrzby.ODESLANO, pokladna.trzba(t.id)!!.stavTrzby)
        val data = Regex("<eet:Data [^>]*>")
        val (z1, z2) = brana.odeslane.map { it.second.xml }
        assertEquals(data.find(z1)!!.value, data.find(z2)!!.value)
        assertContains(z2, "prvni_zaslani=\"false\"")
        assertEquals(1, pokladna.trzbyDne(Pokladna.den(clock.instant())).size) // žádná nová tržba
    }

    @Test
    fun `vysledek se nezapise jine trzbe pod stejnym id (obnova behem odesilani)`() = runTest {
        val brana = FalesnaBrana(ok(Odpovedi.potvrzeni())).apply { cekej = CompletableDeferred() }
        val f = fronta(brana)
        val t = pokladna.evidovat(subjekt, 100, ZpusobPlatby.HOTOVE)
        val odeslani = async(start = CoroutineStart.UNDISPATCHED) { f.odeslat(t.id) } // visí v síti
        // Mezitím obnova zálohy: pod stejným id je jiná tržba (jiná částka i číslo).
        db.transaction {
            db.trzbaQueries.smazatSubjektu(subjekt)
            driver.execute(
                null,
                "INSERT INTO trzba (id, subjekt_id, eic_popl, id_jednotky, id_pokl, porad_cis, dat_trzby, dat_trzby_ms, den, castka, " +
                    "zpusob_platby, pristi_pokus_ms, vytvoreno_ms) VALUES (${t.id}, $subjekt, '${TestCerts.EIC}', 24, 'POKL1', 'Z1-1', " +
                    "'${t.dat_trzby}', ${t.dat_trzby_ms}, '${t.den}', 999, 'HOTOVE', 0, 0)",
                0,
            )
        }
        val jina = db.trzbaQueries.podleId(t.id).executeAsOne()
        assertEquals("Z1-1", jina.porad_cis)
        brana.cekej!!.complete(Unit)
        odeslani.await()
        val po = db.trzbaQueries.podleId(t.id).executeAsOne()
        assertEquals(StavTrzby.CEKA, po.stavTrzby) // POK původní tržby jiné tržbě nepatří
        assertNull(po.pok)
    }

    @Test
    fun `odstupy mezi pokusy`() {
        assertEquals(listOf(1L, 2, 5, 10, 30, 60, 60), (1L..7L).map { EetFronta.odstup(it).toMinutes() })
    }
}
