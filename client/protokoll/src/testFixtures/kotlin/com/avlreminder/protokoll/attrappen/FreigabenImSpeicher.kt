package com.avlreminder.protokoll.attrappen

import com.avlreminder.protokoll.FreigabeNichtGefunden
import com.avlreminder.protokoll.FreigabeStand
import com.avlreminder.protokoll.FreigabenServer
import com.avlreminder.protokoll.NeueOperation
import com.avlreminder.protokoll.ServerOperation
import com.avlreminder.schnittstelle.v1.Umschlag
import com.avlreminder.schnittstelle.v1.UmschlagInhalt

/** Der Server lehnt ab, weil es die ID mit anderem Inhalt schon gibt (already_exists). */
class SchonVergeben(was: String) : Exception("$was ist schon vergeben")

/** Der Server lehnt die Anfrage als ungültig ab (invalid_argument). */
class AnfrageUngueltig(grund: String) : Exception(grund)

/** Die Verbindung brach ab: vorher (nichts geschehen) oder erst nach der Wirkung. */
class NetzWeg : Exception("Netz weg")

/**
 * Der FreigabeDienst im Speicher, für die Tests in `protokoll` und in der App.
 * [fuer] ist der Server, wie ihn ein angemeldetes Konto sieht.
 *
 * KRITISCH: Er verhält sich wie der echte Dienst. Das prüft
 * `FreigabedienstVertragTest` mit denselben Abläufen
 * (proto/testvektoren/freigabendienst.json), die auch der Go-Server bestehen muss.
 * Neues Verhalten gehört zuerst dort hinein.
 *
 * Signaturen, Bündel und Tageslimits prüft er nicht.
 */
class FreigabenImSpeicher(private val seitengroesse: Int = 100) {
    class Freigabe(val mitglieder: MutableList<String>, val umschlaege: MutableList<Umschlag>, val log: MutableList<ServerOperation>) {
        /** Was beim Anlegen kam; nur dieselbe Anfrage gilt als Wiederholung. */
        internal var angelegtMit: List<Any> = emptyList()
    }

    /** Alles, was der Server gespeichert hat. Tests dürfen es verändern, wie ein manipulierter Server. */
    val freigaben = linkedMapOf<String, Freigabe>()

    /** Jeder Aufruf der Reihe nach: Konto und Methode. */
    val aufrufe = mutableListOf<Pair<String, String>>()

    /** Entscheidet vor jedem Aufruf (Konto, Methode), ob er scheitert, bevor etwas geschieht. */
    var vorher: (konto: String, methode: String) -> Throwable? = { _, _ -> null }

    /** Ebenso danach: Die Wirkung ist da, aber die Antwort geht verloren. */
    var danach: (konto: String, methode: String) -> Throwable? = { _, _ -> null }

    /** Ersetzt die ehrliche Antwort beim Holen der Operationen. */
    var gefaelscht: ((ab: Long) -> List<ServerOperation>)? = null

    /** Das Konto verlässt alle Freigaben; seine Operationen bleiben (E-B3-9). */
    fun kontoLoeschen(konto: String) {
        for ((id, f) in freigaben.toMap()) {
            f.mitglieder -= konto
            f.umschlaege.removeAll { empfaenger(it) == konto }
            if (f.mitglieder.isEmpty()) freigaben -= id
        }
    }

    fun fuer(konto: String): FreigabenServer = Sicht(konto)

    private inner class Sicht(private val konto: String) : FreigabenServer {
        override suspend fun anlegen(freigabeId: String, mitglieder: List<String>, umschlaege: List<Umschlag>, erste: NeueOperation) =
            aufruf("anlegen") {
                if (konto !in mitglieder || mitglieder.toSet().size != mitglieder.size) throw AnfrageUngueltig("Mitglieder")
                if (umschlaege.map(::empfaenger).toSet() != mitglieder.toSet()) throw AnfrageUngueltig("Umschläge passen nicht zu den Mitgliedern")
                pruefe(erste)
                // Wer anlegt, steht vorn.
                val sortiert = listOf(konto) + (mitglieder - konto)
                val anfrage = listOf(sortiert, umschlaege.toSet(), erste.operationId, erste.chiffrat.toList())
                val alt = freigaben[freigabeId]
                if (alt == null) {
                    val f = Freigabe(sortiert.toMutableList(), umschlaege.toMutableList(), mutableListOf()).apply { angelegtMit = anfrage }
                    freigaben[freigabeId] = f
                    f.anhaengen(erste)
                } else if (alt.angelegtMit != anfrage) {
                    throw SchonVergeben("Freigabe $freigabeId")
                }
                Unit
            }

        override suspend fun auflisten() = aufruf("auflisten") {
            freigaben.filter { konto in it.value.mitglieder }.toSortedMap()
                .map { (id, f) -> FreigabeStand(id, f.mitglieder.toList(), f.log.maxOfOrNull { it.nummer } ?: 0) }
        }

        override suspend fun mitgliedHinzufuegen(freigabeId: String, kontoId: String, umschlag: Umschlag, operation: NeueOperation) =
            aufruf("mitgliedHinzufuegen") {
                val f = f(freigabeId)
                pruefe(operation)
                if (empfaenger(umschlag) != kontoId) throw AnfrageUngueltig("Umschlag für jemand anderen")
                f.wiederholung(operation) ?: run {
                    if (kontoId in f.mitglieder) throw SchonVergeben("Mitglied $kontoId")
                    f.mitglieder += kontoId
                    f.umschlaege += umschlag
                    f.anhaengen(operation)
                }
            }

        override suspend fun umschlagAblegen(freigabeId: String, umschlag: Umschlag) = aufruf("umschlagAblegen") {
            val f = f(freigabeId)
            if (empfaenger(umschlag) !in f.mitglieder) throw FreigabeNichtGefunden(freigabeId)
            f.umschlaege += umschlag
        }

        // Was sich nicht lesen lässt, gibt er mit heraus: Ein manipulierter Server kann alles liefern.
        override suspend fun umschlaegeHolen(freigabeId: String) = aufruf("umschlaegeHolen") {
            f(freigabeId).umschlaege.filter { u -> empfaenger(u).let { it == null || it == konto } }
        }

        override suspend fun anhaengen(freigabeId: String, operation: NeueOperation) = aufruf("anhaengen") {
            val f = f(freigabeId)
            pruefe(operation)
            f.wiederholung(operation) ?: f.anhaengen(operation)
        }

        override suspend fun operationenHolen(freigabeId: String, ab: Long) = aufruf("operationenHolen") {
            if (ab < 1) throw AnfrageUngueltig("ab $ab")
            gefaelscht?.invoke(ab) ?: f(freigabeId).log.filter { it.nummer >= ab }.take(seitengroesse)
        }

        private fun <T> aufruf(methode: String, block: () -> T): T {
            aufrufe += konto to methode
            vorher(konto, methode)?.let { throw it }
            return block().also { danach(konto, methode)?.let { throw it } }
        }

        // Ein fremdes Konto erfährt nicht, ob es die Freigabe gibt.
        private fun f(id: String) = freigaben[id]?.takeIf { konto in it.mitglieder } ?: throw FreigabeNichtGefunden(id)

        private fun pruefe(op: NeueOperation) {
            if (op.chiffrat.isEmpty() || op.chiffrat.size > MAX_CHIFFRAT) throw AnfrageUngueltig("Chiffrat ${op.chiffrat.size} Bytes")
        }

        /** Nummer derselben, schon angekommenen Operation; null = neu. */
        private fun Freigabe.wiederholung(op: NeueOperation): Long? {
            val alt = log.firstOrNull { it.operationId == op.operationId } ?: return null
            if (alt.absender != konto || !alt.chiffrat.contentEquals(op.chiffrat)) throw SchonVergeben("Operation ${op.operationId}")
            return alt.nummer
        }

        private fun Freigabe.anhaengen(op: NeueOperation): Long {
            val nummer = (log.maxOfOrNull { it.nummer } ?: 0) + 1
            log += ServerOperation(nummer, op.operationId, konto, op.chiffrat)
            return nummer
        }
    }

    private fun empfaenger(u: Umschlag): String? = runCatching { UmschlagInhalt.parseFrom(u.inhalt).empfaenger }.getOrNull()

    private companion object {
        /** So viel nimmt der Server je Operation an (freigaben.proto). */
        const val MAX_CHIFFRAT = 16 shl 10
    }
}
