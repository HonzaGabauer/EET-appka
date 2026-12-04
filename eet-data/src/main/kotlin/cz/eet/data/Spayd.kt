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
    /** Normalizovaný IBAN (bez mezer, velkými písmeny), nebo výjimka, když nesedí kontrolní číslice. */
    public fun normalizovatIban(iban: String): String {
        val i = iban.replace(" ", "").uppercase()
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
