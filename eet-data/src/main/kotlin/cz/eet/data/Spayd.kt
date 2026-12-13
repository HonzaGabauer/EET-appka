package cz.eet.data

import cz.eet.core.EetFormat
import cz.eet.core.EetValidationException
import java.math.BigInteger

/**
 * QR platba ve formátu SPAYD (Short Payment Descriptor, ČBA) – „QR Platba“ českých bank.
 *
 * Příklad: `SPD*1.0*ACC:CZ6508000000192000145399*AM:250.00*CC:CZK*MSG:TRZBA 15*X-VS:15`
 */
public object Spayd {
    private val CISLO_UCTU = Regex("^(?:([0-9]{1,6})-)?([0-9]{2,10})/([0-9]{4})$")
    private val VAHY = intArrayOf(6, 3, 7, 9, 10, 5, 8, 4, 2, 1)

    /**
     * Normalizovaný IBAN (bez mezer, velkými písmeny), nebo výjimka, když nesedí kontrolní číslice.
     * Přijme i české číslo účtu (`19-2000145399/0800`, `2000145399/0800`) a IBAN z něj spočítá.
     */
    public fun normalizovatIban(iban: String): String {
        val i = iban.replace(" ", "").uppercase()
        if ('/' in i) return ibanZCislaUctu(i)
        if (!Regex("^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$").matches(i)) {
            throw EetValidationException("IBAN „$iban“ nemá platný tvar (např. CZ65 0800 0000 1920 0014 5399).")
        }
        if (i.startsWith("CZ") && i.length != 24) throw EetValidationException("Český IBAN má 24 znaků.")
        val prestaveny = (i.substring(4) + i.substring(0, 4)).map { c ->
            if (c.isDigit()) c.toString() else (c - 'A' + 10).toString()
        }.joinToString("")
        if (BigInteger(prestaveny).mod(BigInteger.valueOf(97)) != BigInteger.ONE) {
            throw EetValidationException("IBAN „$iban“ má chybnou kontrolní číslici – zkontrolujte ho.")
        }
        return i
    }

    /** IBAN z českého čísla účtu `[předčíslí-]číslo/kód banky`; kontroluje váhy (modulo 11). */
    public fun ibanZCislaUctu(cislo: String): String {
        val m = CISLO_UCTU.matchEntire(cislo.replace(" ", ""))
            ?: throw EetValidationException(
                "Číslo účtu „$cislo“ nemá platný tvar (např. 19-2000145399/0800 nebo 2000145399/0800).",
            )
        val predcisli = (m.groupValues[1].ifEmpty { "0" }).padStart(6, '0')
        val zaklad = m.groupValues[2].padStart(10, '0')
        val banka = m.groupValues[3]
        if (!modulo11(predcisli) || !modulo11(zaklad) || zaklad.all { it == '0' }) {
            throw EetValidationException("Číslo účtu „$cislo“ neprošlo kontrolou – zkontrolujte ho.")
        }
        val bban = banka + predcisli + zaklad
        // "CZ00" na konec, C = 12, Z = 35.
        val kontrola = 98 - BigInteger(bban + "123500").mod(BigInteger.valueOf(97)).toInt()
        return "CZ" + kontrola.toString().padStart(2, '0') + bban
    }

    /** České číslo účtu z českého IBANu (bez úvodních nul), jinak null. */
    public fun cisloUctu(iban: String): String? {
        val i = iban.replace(" ", "").uppercase()
        if (!Regex("^CZ[0-9]{22}$").matches(i)) return null
        val banka = i.substring(4, 8)
        val predcisli = i.substring(8, 14).trimStart('0')
        val zaklad = i.substring(14).trimStart('0')
        return (if (predcisli.isEmpty()) "" else "$predcisli-") + zaklad + "/" + banka
    }

    private fun modulo11(cislice: String): Boolean {
        val c = cislice.padStart(10, '0')
        return c.indices.sumOf { (c[it] - '0') * VAHY[it] } % 11 == 0
    }

    /**
     * Řetězec pro QR kód. [zprava] se očistí od znaků mimo ASCII a od `*`; [variabilniSymbol]
     * se použije jen tehdy, když je to 1–10 číslic.
     */
    public fun platba(iban: String, castkaHalere: Long, zprava: String, variabilniSymbol: String? = null): String {
        if (castkaHalere <= 0) throw EetValidationException("Částka QR platby musí být kladná.")
        val casti = mutableListOf(
            "SPD",
            "1.0",
            "ACC:${normalizovatIban(iban)}",
            "AM:${EetFormat.amount(castkaHalere)}",
            "CC:CZK",
        )
        val msg = bezDiakritiky(zprava).filter { it in ' '..'~' && it != '*' }.take(60).trim()
        if (msg.isNotEmpty()) casti += "MSG:$msg"
        if (variabilniSymbol != null && Regex("^[0-9]{1,10}$").matches(variabilniSymbol)) casti += "X-VS:$variabilniSymbol"
        return casti.joinToString("*")
    }

    private fun bezDiakritiky(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
}
