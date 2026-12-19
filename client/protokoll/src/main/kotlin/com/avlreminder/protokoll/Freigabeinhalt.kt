package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.Uhr

/**
 * Wer zuletzt geschrieben hat (S3): Uhr, bei Gleichstand die Konto-ID, dann die
 * Operation und die Stelle darin. So hat jede Änderung einen eigenen Platz in
 * der Ordnung, auf allen Geräten gleich.
 */
data class Zeitstempel(val millis: Long, val zaehler: Int, val absender: String, val operationId: String, val stelle: Int) :
    Comparable<Zeitstempel> {
    override fun compareTo(other: Zeitstempel): Int = REIHENFOLGE.compare(this, other)

    private companion object {
        val REIHENFOLGE = compareBy<Zeitstempel>({ it.millis }, { it.zaehler }, { it.absender }, { it.operationId }, { it.stelle })
    }
}

/** Der Wert eines Felds und wer ihn gesetzt hat. */
class Feldwert(val wert: ByteArray, val gesetzt: Zeitstempel)

/** Ein Element einer Liste: der Wert der jüngsten noch gültigen Hinzufügung. */
class Element(
    val wert: ByteArray,
    /** operation_id der Hinzufügungen, die kein Entfernen gesehen hat; ein Entfernen nennt sie. */
    val hinzufuegungen: Set<String>,
)

/**
 * Der gemeinsame Inhalt einer Freigabe, gemischt aus den gültigen Operationen
 * (E-B3-7). `protokoll` kennt keine Reminder: Werte sind Bytes, die nur die App
 * deutet.
 *
 *  - `FeldGesetzt`: Last-Writer-Wins je Pfad nach [Zeitstempel].
 *  - `ElementHinzugefuegt` / `ElementEntfernt`: Listen als Mengen (OR-Set). Ein
 *    Entfernen nennt die Hinzufügungen, die es gesehen hat, und entfernt nur
 *    diese; eine gleichzeitige Hinzufügung bleibt. Der Wert eines Elements ist
 *    der der jüngsten verbliebenen Hinzufügung.
 *
 * KRITISCH: Dieselbe Menge an Operationen ergibt in jeder Reihenfolge denselben
 * Inhalt. Sonst sähen zwei Mitglieder trotz gleichem Log Verschiedenes, sobald
 * eines die Operationen in anderer Reihenfolge bekommt (Seiten, Wiederholung).
 */
class Freigabeinhalt private constructor(
    val felder: Map<String, Feldwert>,
    /** Je Liste die vorhandenen Elemente nach Element-ID. */
    val listen: Map<String, Map<String, Element>>,
) {
    companion object {
        val LEER = Freigabeinhalt(emptyMap(), emptyMap())

        /**
         * Mischt die inhaltlichen Änderungen aus [operationen]. Nur Operationen,
         * die die Verwaltung angenommen hat; Verwaltungsänderungen zählen hier nicht.
         */
        fun aus(operationen: List<GeleseneOperation>): Freigabeinhalt {
            val felder = HashMap<String, Feldwert>()
            // Je (Liste, Element): Hinzufügungen nach operation_id, mit Wert und Zeitstempel.
            val hinzu = HashMap<Pair<String, String>, HashMap<String, Feldwert>>()
            val entfernt = HashMap<Pair<String, String>, HashSet<String>>()
            for (op in operationen) {
                op.inhalt.aenderungenList.forEachIndexed { i, a ->
                    val zeit = zeitstempel(op, i)
                    when (a.artCase) {
                        Aenderung.ArtCase.FELD_GESETZT -> {
                            val alt = felder[a.feldGesetzt.pfad]
                            if (alt == null || alt.gesetzt < zeit) felder[a.feldGesetzt.pfad] = Feldwert(a.feldGesetzt.wert.toByteArray(), zeit)
                        }
                        Aenderung.ArtCase.ELEMENT_HINZUGEFUEGT -> {
                            val e = a.elementHinzugefuegt
                            val je = hinzu.getOrPut(e.liste to e.elementId, ::HashMap)
                            val alt = je[op.operationId]
                            if (alt == null || alt.gesetzt < zeit) je[op.operationId] = Feldwert(e.wert.toByteArray(), zeit)
                        }
                        Aenderung.ArtCase.ELEMENT_ENTFERNT -> {
                            val e = a.elementEntfernt
                            entfernt.getOrPut(e.liste to e.elementId, ::HashSet) += e.hinzufuegungenList
                        }
                        else -> Unit
                    }
                }
            }
            val listen = HashMap<String, HashMap<String, Element>>()
            for ((schluessel, je) in hinzu) {
                val weg = entfernt[schluessel].orEmpty()
                val bleiben = je.filterKeys { it !in weg }
                val juengste = bleiben.values.maxByOrNull { it.gesetzt } ?: continue
                listen.getOrPut(schluessel.first, ::HashMap)[schluessel.second] = Element(juengste.wert, bleiben.keys.toSet())
            }
            return Freigabeinhalt(felder, listen)
        }

        private fun zeitstempel(op: GeleseneOperation, stelle: Int): Zeitstempel {
            val u: Uhr = op.inhalt.uhr
            return Zeitstempel(u.millis, u.zaehler, op.absender, op.operationId, stelle)
        }
    }
}
