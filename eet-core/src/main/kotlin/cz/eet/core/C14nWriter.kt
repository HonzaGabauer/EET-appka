package cz.eet.core

/**
 * Minimální zapisovač XML, který rovnou vydává **kanonickou podobu podle Exclusive XML
 * Canonicalization 1.0** (bez komentářů) – pro omezenou podmnožinu XML, kterou generujeme sami:
 *
 * - deklarace jmenných prostorů se uvádějí jen tam, kde je prvek nebo jeho atribut viditelně
 *   používá a předek ve výstupu je ještě nevykreslil (volající je předává v [start]),
 * - deklarace seřazené podle prefixu, atributy podle (URI jmenného prostoru, lokální jméno),
 * - prázdné prvky vždy jako pár počátečního a koncového tagu,
 * - escapování textu a hodnot atributů dle C14N.
 *
 * Výstup lze vložit do dokumentu beze změny a jeho kanonizace v kontextu dokumentu dá stejné bajty
 * (testy to ověřují nezávislou implementací z JDK).
 */
internal class C14nWriter {
    private val sb = StringBuilder()
    private val open = ArrayDeque<String>()

    /** Kvalifikovaný atribut. [nsUri] je prázdné pro atribut bez jmenného prostoru. */
    class Attr(val nsUri: String, val qName: String, val value: String) {
        val localName: String get() = qName.substringAfter(':')
    }

    fun start(qName: String, namespaces: Map<String, String> = emptyMap(), attrs: List<Attr> = emptyList()): C14nWriter {
        sb.append('<').append(qName)
        for ((prefix, uri) in namespaces.toSortedMap()) {
            sb.append(" xmlns:").append(prefix).append("=\"").append(escapeAttr(uri)).append('"')
        }
        val sorted = attrs.sortedWith(compareBy<Attr>({ it.nsUri }, { it.localName }))
        for (a in sorted) {
            sb.append(' ').append(a.qName).append("=\"").append(escapeAttr(a.value)).append('"')
        }
        sb.append('>')
        open.addLast(qName)
        return this
    }

    fun text(value: String): C14nWriter {
        sb.append(escapeText(value))
        return this
    }

    fun end(): C14nWriter {
        sb.append("</").append(open.removeLast()).append('>')
        return this
    }

    fun empty(qName: String, namespaces: Map<String, String> = emptyMap(), attrs: List<Attr> = emptyList()): C14nWriter =
        start(qName, namespaces, attrs).end()

    override fun toString(): String {
        check(open.isEmpty()) { "Neuzavřené prvky: $open" }
        return sb.toString()
    }

    companion object {
        fun attr(name: String, value: String): Attr = Attr("", name, value)

        fun escapeAttr(s: String): String = buildString(s.length) {
            for (c in s) when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '"' -> append("&quot;")
                '\t' -> append("&#x9;")
                '\n' -> append("&#xA;")
                '\r' -> append("&#xD;")
                else -> append(c)
            }
        }

        fun escapeText(s: String): String = buildString(s.length) {
            for (c in s) when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\r' -> append("&#xD;")
                else -> append(c)
            }
        }
    }
}
