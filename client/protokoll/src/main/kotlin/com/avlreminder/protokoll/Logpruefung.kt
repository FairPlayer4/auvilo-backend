package com.avlreminder.protokoll

/**
 * Das Log einer Freigabe passt nicht zusammen (B3-5): Der Server hat etwas
 * weggelassen, umsortiert oder Mitglieder in getrennten Verläufen gehalten,
 * oder ein Gerät hat sich verzählt. Ab [nummer] zählt nichts mehr, und dieses
 * Gerät schreibt nicht mehr in die Freigabe.
 */
data class Logstoerung(
    /** Nummer im Log des Servers, ab der nichts mehr zählt; null = das ganze Log zählt (die eigene fehlt am Ende). */
    val nummer: Long?,
    val grund: String,
)

/** Die letzte eigene Operation dieses Geräts in einer Freigabe, die der Server angenommen hat. */
data class EigeneOperation(val nummer: Long, val operationId: String)

/**
 * Was sich ein Gerät je Freigabe über das Log merkt (B3-5, E-B3e-6): seine letzte
 * angenommene Operation und die höchste Nummer, die es gesehen hat. Nur so merkt
 * es, wenn der Server später etwas weglässt. Liegt nur auf diesem Gerät.
 */
interface EigeneOperationenAblage {
    fun laden(freigabeId: String): EigeneOperation?

    fun speichern(freigabeId: String, letzte: EigeneOperation)

    /** Die höchste Nummer eines ungestörten Logs, die dieses Gerät gelesen hat; 0 = noch keine. */
    fun gesehen(freigabeId: String): Long

    /** Merkt sich [nummer]. [Freigaben] ruft das nur mit einer höheren als der bekannten auf. */
    fun gesehenSpeichern(freigabeId: String, nummer: Long)
}

/**
 * Prüft das Log einer Freigabe auf Lücken und getrennte Verläufe (B3-5, E-B3-6).
 *
 * Ein Strom ist alles, was ein Gerät eines Kontos schreibt (Absender und
 * `geraet`). Regeln, in der Reihenfolge des Servers:
 *  1. Die Nummern eines Stroms laufen ab 1 ohne Lücke und ohne Wiederholung.
 *  2. Der Vorgänger ist eine Operation weiter vorn im Log; leer nur bei der ersten.
 *  3. Der Vorgänger liegt nicht vor der vorigen Operation desselben Stroms: Ein
 *     Gerät kennt seine eigenen Operationen.
 *  4. Die letzte eigene Operation, die der Server angenommen hat, steht im Log.
 *  5. Das Log reicht mindestens so weit wie beim letzten Lesen (E-B3e-6). Es zählen
 *     nur lesbare Operationen: Sonst könnte der Server eine durch Müll ersetzen.
 *
 * KRITISCH: Signaturen allein erkennen kein Weglassen („Person entfernt“, eine
 * Terminabsage). Ein Server, der Mitglieder in getrennten Verläufen hält, fällt
 * auf, sobald eine Operation aus dem einen Zweig im anderen ankommt (Regel 2),
 * oder wenn er einem Gerät dessen eigene Operation vorenthält (Regel 3 und 4).
 */
object Logpruefung {
    /**
     * @param log die lesbaren Operationen in der Reihenfolge des Servers.
     * @param eigenerStrom dieses Gerät.
     * @param letzteEigene die letzte eigene Operation, die der Server angenommen hat (Ablage).
     * @param gesehen die höchste Nummer, die dieses Gerät schon gelesen hat (Ablage); 0 = keine.
     * @return die erste Störung, oder null, wenn alles zusammenpasst.
     */
    fun pruefen(log: List<GeleseneOperation>, eigenerStrom: Strom, letzteEigene: EigeneOperation?, gesehen: Long): Logstoerung? {
        val position = HashMap<String, Int>()
        val letzte = HashMap<Strom, Pair<Long, Int>>()
        log.forEachIndexed { i, op ->
            val strom = Strom.von(op)
            val (vorige, vorigeStelle) = letzte[strom] ?: (0L to -1)
            val nummer = op.inhalt.nummer
            if (nummer != vorige + 1) {
                val art = if (nummer > vorige + 1) "Lücke: Nummer ${vorige + 1} fehlt" else "Nummer $nummer doppelt"
                return Logstoerung(op.nummer, "$art bei $strom")
            }
            val vorgaenger = op.inhalt.vorgaenger.toByteArray()
            if (i == 0) {
                if (vorgaenger.isNotEmpty()) return Logstoerung(op.nummer, "Erste Operation nennt einen Vorgänger")
            } else {
                val stelle = position[vorgaenger.hex()]
                    ?: return Logstoerung(op.nummer, "Vorgänger unbekannt (getrennter Verlauf oder umsortiert)")
                if (stelle < vorigeStelle) {
                    return Logstoerung(op.nummer, "$strom kannte seine eigene vorige Operation nicht (getrennter Verlauf)")
                }
            }
            position.putIfAbsent(op.hash.hex(), i)
            letzte[strom] = nummer to i
        }
        if (letzteEigene != null) {
            val e = letzteEigene
            val da = log.any { Strom.von(it) == eigenerStrom && it.inhalt.nummer == e.nummer && it.operationId == e.operationId }
            if (!da) return Logstoerung(null, "Eigene Operation ${e.nummer} (${e.operationId}) fehlt im Log")
        }
        val letzteNummer = log.maxOfOrNull { it.nummer } ?: 0
        if (letzteNummer < gesehen) return Logstoerung(null, "Log endet bei $letzteNummer, gesehen war schon $gesehen")
        return null
    }

    /** Ein schreibendes Gerät: Konto und Geräte-ID (leer vor B3c). */
    data class Strom(val absender: String, val geraet: String) {
        override fun toString() = if (geraet.isEmpty()) absender else "$absender/$geraet"

        companion object {
            fun von(op: GeleseneOperation) = Strom(op.absender, op.inhalt.geraet)
        }
    }
}
