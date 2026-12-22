package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.Rolle
import com.avlreminder.schnittstelle.v1.Stufe

/** Die erste Operation einer Freigabe fehlt oder legt sie nicht gültig an. */
class FreigabeUngueltig(grund: String) : Exception(grund)

/** Ein klassischer Umschlag in einer X-Wing-Freigabe ohne vollständige Herabstufung (E-B3-5). */
class UmschlagNichtErlaubt(grund: String) : Exception(grund)

/** Eine Operation, die gegen die Regeln verstößt; sie zählt nicht (alle ihre Änderungen). */
data class AbgelehnteOperation(val nummer: Long, val grund: String)

/** Eine beantragte Herabstufung und wer zugestimmt hat (E-B3-5). */
data class Herabstufung(
    /** operation_id der Operation mit `Herabgestuft`. */
    val operationId: String,
    /** Alle, die bei der Herabstufung Mitglied waren: Sie müssen zustimmen. */
    val noetig: Set<String>,
    /** Wer zugestimmt hat; der Absender der Herabstufung mit ihr selbst. */
    val zugestimmt: Set<String>,
) {
    val vollstaendig: Boolean get() = zugestimmt.containsAll(noetig)

    /** Wer noch zustimmen muss. */
    val fehlt: Set<String> get() = noetig - zugestimmt
}

/**
 * Der Verwaltungsstand einer Freigabe, nur aus dem signierten Log berechnet
 * (E-B3-4, E-B3-5): Stufe, Mitglieder und Herabstufungen. Die Mitgliederliste
 * des Servers zählt dafür nicht; sie sperrt nur den Zugang.
 *
 * Regeln (formate.md „Operation“, b3-entwurf.md E-B3-5):
 *  - Die erste Operation (Nummer 1) beginnt mit `Angelegt`: Stufe, Mitglieder
 *    (eindeutig, der Absender dabei, Rolle `mitglied`). Sonst ist die ganze
 *    Freigabe ungültig.
 *  - Jede weitere Operation zählt nur, wenn ihr Absender zu diesem Zeitpunkt
 *    Mitglied ist und jede ihrer Änderungen erlaubt ist; sonst zählt keine ihrer
 *    Änderungen (sie steht in [abgelehnt]).
 *  - `Herabgestuft` nur in einer X-Wing-Freigabe, die noch nicht herabgestuft
 *    ist. Nötig ist danach die Zustimmung aller, die in dem Moment Mitglied sind.
 *  - `Zugestimmt` nur zu einer Herabstufung, die vorher im Log steht, und nur von
 *    jemandem, der bei ihr Mitglied war.
 */
class Freigabeverwaltung private constructor(
    /** Die Stufe aus `Angelegt`. */
    val stufe: Stufe,
    /** Konto-IDs in der Reihenfolge des Beitritts. */
    val mitglieder: List<String>,
    /** Je Mitglied die Nummer der Operation, mit der es dazukam; 1 = von Anfang an. */
    val beitritt: Map<String, Long>,
    val herabstufungen: List<Herabstufung>,
    val abgelehnt: List<AbgelehnteOperation>,
) {
    /** Ob klassische Umschläge erlaubt sind: klassisch angelegt oder vollständig herabgestuft. */
    val klassischErlaubt: Boolean
        get() = stufe == Stufe.STUFE_KLASSISCH || herabstufungen.any { it.vollstaendig }

    fun istMitglied(kontoId: String) = kontoId in mitglieder

    /**
     * KRITISCH (E-B3-5): Ein Umschlag gilt nur von einem Mitglied, und klassisch
     * in einer X-Wing-Freigabe nur nach vollständiger Herabstufung. Sonst könnte
     * ein Mitglied (oder der Server mit einem gestohlenen Gerät) den Schutz vor
     * Quantenrechnern still abschalten.
     *
     * @throws UmschlagNichtErlaubt wenn nicht.
     */
    fun pruefeUmschlag(u: EntpackterUmschlag) {
        if (!istMitglied(u.absender)) throw UmschlagNichtErlaubt("Absender ${u.absender} ist nicht Mitglied")
        if (u.stufe == Stufe.STUFE_KLASSISCH && !klassischErlaubt) {
            throw UmschlagNichtErlaubt("Klassischer Umschlag in einer X-Wing-Freigabe ohne Herabstufung")
        }
    }

    companion object {
        /**
         * Berechnet den Stand aus dem Log, in der Reihenfolge des Servers.
         *
         * @throws FreigabeUngueltig wenn die erste Operation fehlt oder die
         *   Freigabe nicht gültig anlegt.
         */
        fun aus(log: List<GeleseneOperation>): Freigabeverwaltung {
            val erste = log.firstOrNull() ?: throw FreigabeUngueltig("Log ist leer")
            if (erste.nummer != 1L) throw FreigabeUngueltig("Log beginnt nicht mit Nummer 1")
            val angelegt = erste.inhalt.aenderungenList.firstOrNull()
                ?.takeIf { it.artCase == Aenderung.ArtCase.ANGELEGT }?.angelegt
                ?: throw FreigabeUngueltig("Erste Operation legt die Freigabe nicht an")
            val stufe = angelegt.stufe
            if (stufe != Stufe.STUFE_KLASSISCH && stufe != Stufe.STUFE_XWING) throw FreigabeUngueltig("Stufe $stufe unbekannt")
            val anfang = angelegt.mitgliederList.map { it.kontoId }
            if (anfang.toSet().size != anfang.size) throw FreigabeUngueltig("Mitglied doppelt")
            if (erste.absender !in anfang) throw FreigabeUngueltig("Wer anlegt, ist nicht Mitglied")
            if (angelegt.mitgliederList.any { it.rolle != Rolle.ROLLE_MITGLIED }) throw FreigabeUngueltig("Rolle unbekannt")

            val stand = Stand(stufe, anfang.toMutableList())
            stand.anwenden(erste, erste.inhalt.aenderungenList.drop(1))?.let {
                throw FreigabeUngueltig("Erste Operation: $it")
            }
            val beitritt = LinkedHashMap<String, Long>()
            stand.mitglieder.forEach { beitritt[it] = erste.nummer }
            val abgelehnt = mutableListOf<AbgelehnteOperation>()
            for (op in log.drop(1)) {
                val grund = if (!stand.istMitglied(op.absender)) {
                    "Absender ${op.absender} ist nicht Mitglied"
                } else {
                    stand.anwenden(op, op.inhalt.aenderungenList)
                }
                if (grund != null) abgelehnt += AbgelehnteOperation(op.nummer, grund)
                stand.mitglieder.forEach { beitritt.putIfAbsent(it, op.nummer) }
            }
            return Freigabeverwaltung(stufe, stand.mitglieder.toList(), beitritt, stand.herabstufungen.toList(), abgelehnt)
        }
    }

    /** Veränderlicher Zwischenstand beim Durchgehen des Logs. */
    private class Stand(val stufe: Stufe, var mitglieder: MutableList<String>) {
        var herabstufungen = mutableListOf<Herabstufung>()

        fun istMitglied(k: String) = k in mitglieder

        /**
         * Wendet alle [aenderungen] von [op] an oder keine. Liefert den Grund,
         * wenn eine nicht erlaubt ist (dann bleibt der Stand unverändert).
         */
        fun anwenden(op: GeleseneOperation, aenderungen: List<Aenderung>): String? {
            if (op.inhalt.aenderungenCount == 0) return "Operation ohne Änderung"
            val neueMitglieder = mitglieder.toMutableList()
            val neueHerabstufungen = herabstufungen.toMutableList()
            for (a in aenderungen) {
                when (a.artCase) {
                    Aenderung.ArtCase.ANGELEGT -> return "Angelegt nur in der ersten Operation"
                    Aenderung.ArtCase.MITGLIED_HINZUGEFUEGT -> {
                        val m = a.mitgliedHinzugefuegt.mitglied
                        if (m.kontoId in neueMitglieder) return "${m.kontoId} ist schon Mitglied"
                        if (m.rolle != Rolle.ROLLE_MITGLIED) return "Rolle unbekannt"
                        neueMitglieder += m.kontoId
                    }
                    Aenderung.ArtCase.HERABGESTUFT -> {
                        if (stufe != Stufe.STUFE_XWING) return "Herabstufen nur in einer X-Wing-Freigabe"
                        if (neueHerabstufungen.any { it.vollstaendig }) return "Freigabe ist schon herabgestuft"
                        neueHerabstufungen += Herabstufung(op.operationId, neueMitglieder.toSet(), setOf(op.absender))
                    }
                    Aenderung.ArtCase.ZUGESTIMMT -> {
                        val ziel = a.zugestimmt.herabstufung
                        val i = neueHerabstufungen.indexOfFirst { it.operationId == ziel }
                        if (i < 0) return "Zustimmung zu einer Herabstufung, die vorher nicht im Log steht"
                        val h = neueHerabstufungen[i]
                        if (op.absender !in h.noetig) return "${op.absender} war bei der Herabstufung nicht Mitglied"
                        neueHerabstufungen[i] = h.copy(zugestimmt = h.zugestimmt + op.absender)
                    }
                    // Inhaltliche Änderungen mischt Freigabeinhalt; für die Verwaltung zählen sie nicht.
                    Aenderung.ArtCase.FELD_GESETZT, Aenderung.ArtCase.EIGENES_FELD_GESETZT,
                    Aenderung.ArtCase.ELEMENT_HINZUGEFUEGT, Aenderung.ArtCase.ELEMENT_ENTFERNT,
                    -> Unit
                    else -> return "Änderung unbekannt"
                }
            }
            mitglieder = neueMitglieder
            herabstufungen = neueHerabstufungen
            return null
        }
    }
}
