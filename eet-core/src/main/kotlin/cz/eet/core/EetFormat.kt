package cz.eet.core

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Formáty položek datové zprávy (Popis datového rozhraní v1.2, kap. 3.3.3) a jejich kontrola.
 */
public object EetFormat {

    /** Časová zóna, ve které se uvádí `dat_odesl` a `dat_trzby`. */
    public val PRAGUE: ZoneId = ZoneId.of("Europe/Prague")

    // `xxx` = vždy ±hh:mm (nikdy "Z"); spec 3.3.3.2 chce místní čas s povinným posunem.
    private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx")

    /** Nejvyšší absolutní hodnota částky v haléřích: 99 999 999,99 Kč. */
    public const val MAX_HALERE: Long = 9_999_999_999L

    public val EIC: Regex = Regex("^CZ[0-9]{8,10}$")
    public val STRING20: Regex = Regex("^[0-9a-zA-Z.,:;/#\\-_ ]{1,20}$")
    public val STRING25: Regex = Regex("^[0-9a-zA-Z.,:;/#\\-_ ]{1,25}$")
    public val DATE_TIME_PATTERN: Regex = Regex("^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(Z|[+\\-]\\d\\d:\\d\\d)$")
    public val POK: Regex =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}-[0-9a-fA-F]{2}$")
    private val AMOUNT_PATTERN: Regex = Regex("^((0|-?[1-9]\\d{0,7})\\.\\d\\d|-0\\.(0[1-9]|[1-9]\\d))$")

    /**
     * Datum a čas v zóně Europe/Prague s posunem, bez milisekund:
     * `2027-01-07T22:01:00+01:00`, v létě `+02:00`.
     */
    public fun dateTime(instant: Instant, zone: ZoneId = PRAGUE): String =
        DATE_TIME.format(instant.truncatedTo(ChronoUnit.SECONDS).atZone(zone))

    /** Částka v haléřích → přesně dvě desetinná místa (`250.00`, `-0.01`), nikdy `-0.00`. */
    public fun amount(halere: Long): String {
        if (halere > MAX_HALERE || halere < -MAX_HALERE) {
            throw EetValidationException("Částka ${halere / 100} Kč je mimo povolený rozsah ±99 999 999,99 Kč.")
        }
        val abs = Math.abs(halere)
        val sign = if (halere < 0) "-" else ""
        return sign + (abs / 100).toString() + "." + (abs % 100).toString().padStart(2, '0')
    }

    /** Převod částky v korunách (max. 2 desetinná místa) na haléře. */
    public fun halere(koruny: BigDecimal): Long {
        val scaled = koruny.movePointRight(2)
        try {
            return scaled.setScale(0).longValueExact()
        } catch (e: ArithmeticException) {
            throw EetValidationException("Částka $koruny musí mít nejvýš 2 desetinná místa.")
        }
    }

    /** True, pokud řetězec vyhovuje vzoru `CastkaType` z XSD. */
    public fun isValidAmount(text: String): Boolean = AMOUNT_PATTERN.matches(text)

    /** Povolené znaky ve všech položkách: ASCII 9, 10, 13, 32–126 (spec 3.1). */
    public fun isAllowedText(text: String): Boolean =
        text.all { it == '\t' || it == '\n' || it == '\r' || it in ' '..'~' }
}

/** Neplatná vstupní data – zprávu nemá smysl sestavovat ani odesílat. */
public class EetValidationException(message: String) : IllegalArgumentException(message)
