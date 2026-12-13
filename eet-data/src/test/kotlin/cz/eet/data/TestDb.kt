package cz.eet.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.eet.data.db.EetDatabase
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Properties

fun novaDb(): EetDatabase = novaDbSDriverem().first

fun novaDbSDriverem(): Pair<EetDatabase, SqlDriver> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { put("foreign_keys", "true") })
    EetDatabase.Schema.create(driver)
    return EetDatabase(driver) to driver
}

/** Označí všechny čekající tržby jako odeslané (obnova zálohy s neodeslanými tržbami navíc nejde). */
fun EetDatabase.vseOdeslano() = trzbaQueries.vsechny().executeAsList().filter { it.stav == "CEKA" }.forEachIndexed { i, t ->
    trzbaQueries.oznacitOdeslano("987a6be5-6af5-44f3-b4fc-%012d-02".format(t.id), 0, null, t.id)
}

/** Hodiny, které se posouvají jen ručně. */
class TestClock(var ted: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
    override fun instant(): Instant = ted
    fun posun(d: Duration) { ted = ted.plus(d) }
}

object Odpovedi {
    private fun envelope(inner: String) =
        """<?xml version="1.0" encoding="UTF-8"?><soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" """ +
            """xmlns:eet="http://fs.gov.cz/eet/schema/v4"><soapenv:Header/><soapenv:Body><eet:Odpoved>$inner</eet:Odpoved>""" +
            """</soapenv:Body></soapenv:Envelope>"""

    /** Místo [UUID] dosadí falešná brána uuid_zpravy odeslané zprávy. */
    const val UUID = "{uuid}"

    fun potvrzeni(
        pok: String = "d2da4752-a254-4dc1-a3f7-986a62bcf217-02",
        test: Boolean = false,
        varovani: String = "",
        uuid: String? = UUID,
    ) =
        envelope(
            """<eet:Hlavicka ${uuid?.let { "uuid_zpravy=\"$it\" " }.orEmpty()}dat_prij="2027-02-01T10:00:00+01:00"/>""" +
                """<eet:Potvrzeni pok="$pok"${if (test) " test=\"true\"" else ""}/>$varovani""",
        )

    fun chyba(kod: Int, text: String = "Chyba") =
        envelope("""<eet:Hlavicka dat_odmit="2027-02-01T10:00:00+01:00"/><eet:Chyba kod="$kod">$text</eet:Chyba>""")
}
