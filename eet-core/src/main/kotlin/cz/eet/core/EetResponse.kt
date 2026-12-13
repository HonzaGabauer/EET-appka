package cz.eet.core

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Varování o propustné chybě – tržba je přesto přijata. */
public data class EetVarovani(val kod: Int, val text: String)

/** Rozparsovaná odpověď brány EET. */
public sealed class EetOdpoved {
    public abstract val varovani: List<EetVarovani>

    /**
     * Tržba přijata, POK = potvrzení. [test] je true, když odpověď nese `test="true"` nebo POK končí
     * `-ff` – takový POK není platným potvrzovacím kódem.
     */
    public data class Potvrzeni(
        val pok: String,
        val test: Boolean,
        val uuidZpravy: String?,
        val datPrij: String?,
        override val varovani: List<EetVarovani>,
    ) : EetOdpoved()

    /** Chybová zpráva. Kód 0 = úspěch ověřovacího režimu, -1 = dočasná chyba. */
    public data class Chyba(
        val kod: Int,
        val text: String,
        val test: Boolean,
        val uuidZpravy: String?,
        val datOdmit: String?,
        override val varovani: List<EetVarovani>,
    ) : EetOdpoved()

    /** Odpověď nejde použít (SOAP Fault, neplatné XML, chybí POK…). Bezpečné je poslat znovu později. */
    public data class Neplatna(val duvod: String) : EetOdpoved() {
        override val varovani: List<EetVarovani> get() = emptyList()
    }

    /** Co s tržbou dál. */
    public val vysledek: EetVysledek
        get() = when (this) {
            is Potvrzeni -> EetVysledek.POTVRZENO
            is Chyba -> when (kod) {
                0 -> EetVysledek.OVERENO
                -1 -> EetVysledek.OPAKOVAT
                else -> EetVysledek.ODMITNUTO
            }
            is Neplatna -> EetVysledek.OPAKOVAT
        }
}

public enum class EetVysledek {
    /** Tržba evidována, máme POK. */
    POTVRZENO,

    /** Ověřovací režim proběhl v pořádku (kód 0), nic se neevidovalo. */
    OVERENO,

    /** Dočasná chyba (-1, neplatná odpověď, síť) – poslat znovu později s novým uuid_zpravy. */
    OPAKOVAT,

    /** Trvalá chyba dat/podpisu – ukázat uživateli. */
    ODMITNUTO,
}

public object EetResponseParser {
    private const val NS_SOAP = "http://schemas.xmlsoap.org/soap/envelope/"

    public fun parse(xml: String): EetOdpoved {
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) return EetOdpoved.Neplatna("Odpověď obsahuje DOCTYPE")
        val doc = try {
            newFactory().newDocumentBuilder().parse(InputSource(StringReader(xml)))
        } catch (e: Exception) {
            return EetOdpoved.Neplatna("Odpověď EET není platné XML: ${e.message}")
        }

        val odpoved = doc.getElementsByTagNameNS(EetMessageBuilder.NS_EET, "Odpoved").item(0) as Element?
        if (odpoved == null) {
            val fault = doc.getElementsByTagNameNS(NS_SOAP, "Fault").item(0) as Element?
            if (fault != null) {
                val msg = child(fault, null, "faultstring")?.textContent?.let(::normalize).orEmpty()
                return EetOdpoved.Neplatna("SOAP Fault: $msg")
            }
            return EetOdpoved.Neplatna("Odpověď neobsahuje element Odpoved")
        }

        val hlavicka = child(odpoved, EetMessageBuilder.NS_EET, "Hlavicka")
        val uuid = hlavicka?.attrOrNull("uuid_zpravy")
        val varovani = children(odpoved, EetMessageBuilder.NS_EET, "Varovani").mapNotNull { v ->
            v.attrOrNull("kod_varov")?.toIntOrNull()?.let { EetVarovani(it, normalize(v.textContent)) }
        }

        child(odpoved, EetMessageBuilder.NS_EET, "Potvrzeni")?.let { p ->
            val pok = p.attrOrNull("pok")
            if (pok == null || !EetFormat.POK.matches(pok)) {
                return EetOdpoved.Neplatna("Odpověď EET obsahuje neplatný POK")
            }
            // POK z neprodukčního prostředí končí „-ff“ (Fiktivní) – i bez atributu test to není platný POK.
            val test = isTrue(p.attrOrNull("test")) || pok.endsWith("-ff", ignoreCase = true)
            return EetOdpoved.Potvrzeni(pok, test, uuid, hlavicka?.attrOrNull("dat_prij"), varovani)
        }
        child(odpoved, EetMessageBuilder.NS_EET, "Chyba")?.let { c ->
            val kod = c.attrOrNull("kod")?.toIntOrNull()
                ?: return EetOdpoved.Neplatna("Chybová odpověď EET bez kódu")
            return EetOdpoved.Chyba(
                kod, normalize(c.textContent), isTrue(c.attrOrNull("test")), uuid, hlavicka?.attrOrNull("dat_odmit"), varovani,
            )
        }
        return EetOdpoved.Neplatna("Odpověď neobsahuje Potvrzeni ani Chyba")
    }

    private fun newFactory(): DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
        // Ne každý parser (Android) tyto vlastnosti zná – DOCTYPE stejně odmítáme výš.
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
    }

    private fun Element.attrOrNull(name: String): String? = if (hasAttribute(name)) getAttribute(name) else null

    private fun isTrue(v: String?) = v == "true" || v == "1"

    private fun normalize(s: String) = s.trim().replace(Regex("\\s+"), " ")

    private fun children(parent: Element, ns: String?, local: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.localName == local && (ns == null || n.namespaceURI == ns)) out += n
        }
        return out
    }

    private fun child(parent: Element, ns: String?, local: String): Element? = children(parent, ns, local).firstOrNull()
}
