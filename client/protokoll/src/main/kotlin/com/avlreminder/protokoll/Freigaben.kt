package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.Angelegt
import com.avlreminder.protokoll.inhalt.v1.ElementEntfernt
import com.avlreminder.protokoll.inhalt.v1.Herabgestuft
import com.avlreminder.protokoll.inhalt.v1.Mitglied
import com.avlreminder.protokoll.inhalt.v1.MitgliedHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.protokoll.inhalt.v1.Rolle
import com.avlreminder.protokoll.inhalt.v1.Uhr
import com.avlreminder.protokoll.inhalt.v1.Zugestimmt
import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.schnittstelle.v1.Umschlag
import com.google.protobuf.ByteString
import java.security.SecureRandom

/** Die Freigabe gibt es nicht, oder das eigene Konto ist nicht Mitglied (not_found). */
class FreigabeNichtGefunden(freigabeId: String) : Exception("Freigabe $freigabeId nicht gefunden")

/**
 * Eine Grenze des Servers ist erreicht (resource_exhausted): Mitglieder,
 * Freigaben je Konto, Operationen je Freigabe oder Tageslimit (b3-entwurf.md).
 */
class FreigabenGrenze : Exception("Grenze für Freigaben erreicht (Mitglieder, Freigaben, Operationen oder Tageslimit)")

/**
 * Die Freigabe ist X-Wing, und das neue Mitglied (oder dieses Gerät) kann kein
 * X-Wing: Erst herabstufen und alle zustimmen lassen (E-B3-5).
 */
class HerabstufungNoetig(grund: String) : Exception(grund)

/**
 * Die Aktion ist in dieser Freigabe nicht erlaubt (schon Mitglied, nicht
 * Mitglied, Herabstufung einer klassischen Freigabe, Zustimmung ohne
 * Herabstufung …). Geprüft wird vor dem Senden mit denselben Regeln wie in
 * [Freigabeverwaltung]: Eine Operation, die die anderen Geräte ablehnen
 * würden, geht gar nicht erst zum Server.
 */
class FreigabeAktionUnzulaessig(grund: String) : Exception(grund)

/**
 * Das Log der Freigabe passt nicht zusammen (B3-5): Dieses Gerät schreibt nicht
 * mehr hinein, bis es wieder passt. Die App zeigt einen Hinweis und schickt ein
 * Diagnose-Ereignis (ohne Inhalt).
 */
class LogGestoert(val stoerung: Logstoerung) : Exception("Log der Freigabe gestört: ${stoerung.grund}")

/** Eine Operation, wie sie zum Server geht (freigaben.proto, NeueOperation). */
class NeueOperation(val operationId: String, val chiffrat: ByteArray)

/** Eine Freigabe, wie der Server sie auflistet (freigaben.proto, FreigabeUebersicht). */
class FreigabeStand(val freigabeId: String, val mitglieder: List<String>, val letzteNummer: Long)

/** Die Freigaben auf dem Server (FreigabeDienst, freigaben.proto). */
interface FreigabenServer {
    suspend fun anlegen(freigabeId: String, mitglieder: List<String>, umschlaege: List<Umschlag>, erste: NeueOperation)

    suspend fun auflisten(): List<FreigabeStand>

    /** @return Nummer der Operation. @throws FreigabeNichtGefunden */
    suspend fun mitgliedHinzufuegen(freigabeId: String, kontoId: String, umschlag: Umschlag, operation: NeueOperation): Long

    /** @throws FreigabeNichtGefunden */
    suspend fun umschlagAblegen(freigabeId: String, umschlag: Umschlag)

    /** Die Umschläge für das eigene Konto. @throws FreigabeNichtGefunden */
    suspend fun umschlaegeHolen(freigabeId: String): List<Umschlag>

    /** @return Nummer der Operation. @throws FreigabeNichtGefunden */
    suspend fun anhaengen(freigabeId: String, operation: NeueOperation): Long

    /** Höchstens 100 Operationen ab Nummer [ab], aufsteigend; leer am Ende. @throws FreigabeNichtGefunden */
    suspend fun operationenHolen(freigabeId: String, ab: Long): List<ServerOperation>
}

/** Eine geöffnete Freigabe: Schlüssel, geprüftes Log und daraus Verwaltung und Inhalt. */
class GeoeffneteFreigabe internal constructor(
    val freigabeId: String,
    /** Der Verwaltungsstand aus den Operationen vor einer [stoerung]. */
    val verwaltung: Freigabeverwaltung,
    /** Alle lesbaren Operationen in der Reihenfolge des Servers, auch die nach einer [stoerung]. */
    val operationen: List<GeleseneOperation>,
    /** Operationen, die sich nicht öffnen ließen (Chiffrat, Signatur, IDs); sie zählen nicht. */
    val nichtLesbar: List<AbgelehnteOperation>,
    /** Mit welcher Stufe der eigene Umschlag verpackt war. */
    val eigeneStufe: Stufe,
    /** Lücke oder getrennter Verlauf im Log (B3-5); null, wenn alles passt. */
    val stoerung: Logstoerung?,
    /** Der gemischte Inhalt aus den angenommenen Operationen vor einer [stoerung] (E-B3-7). */
    val inhalt: Freigabeinhalt,
    internal val schluessel: SymmetrischerSchluessel,
    internal val version: Int,
)

/**
 * Abläufe für Freigaben (E-B3-4 bis E-B3-6), für App und Test-Client.
 *
 * @param geraet Geräte-ID dieses Geräts (Geräte-Log); die Nummer der Operationen zählt je Gerät.
 * @param eigene wo sich dieses Gerät seine letzte angenommene Operation je Freigabe merkt.
 * @param buendelVon geprüfte Bündel der Kontakte (das eigene kennt die Klasse selbst).
 * @param xwing null auf Geräten ohne X-Wing (unter Android 17, Test-Client).
 */
class Freigaben(
    private val eigenesKonto: String,
    private val geraet: String,
    private val person: Personenschluessel,
    private val eigenesBuendel: Personenbuendel,
    private val server: FreigabenServer,
    private val eigene: EigeneOperationenAblage,
    buendelVon: (String) -> Personenbuendel?,
    private val xwing: XwingVerfahren?,
    private val jetzt: () -> Long = System::currentTimeMillis,
    private val zufall: SecureRandom = SecureRandom(),
) {
    private val buendel: (String) -> Personenbuendel? = { k -> if (k == eigenesKonto) eigenesBuendel else buendelVon(k) }

    /** Ob dieses Gerät X-Wing-Umschläge verpacken und öffnen kann. */
    val kannXwing: Boolean get() = xwing != null && eigenesBuendel.kannXwing

    suspend fun auflisten(): List<FreigabeStand> = server.auflisten()

    /**
     * Legt eine Freigabe mit [andere] (ohne das eigene Konto) und [stufe] an.
     *
     * @return die neue Freigabe-ID.
     * @throws HerabstufungNoetig wenn die Stufe X-Wing ist und jemand (auch dieses
     *   Gerät) kein X-Wing kann.
     */
    suspend fun anlegen(andere: List<Personenbuendel>, stufe: Stufe): String {
        require(stufe == Stufe.STUFE_KLASSISCH || stufe == Stufe.STUFE_XWING) { "Stufe $stufe" }
        val alle = listOf(eigenesBuendel) + andere.filter { it.kontoId != eigenesKonto }
        if (alle.map { it.kontoId }.toSet().size != alle.size) throw FreigabeAktionUnzulaessig("Mitglied doppelt")
        if (stufe == Stufe.STUFE_XWING) {
            if (!kannXwing) throw HerabstufungNoetig("Dieses Gerät kann kein X-Wing")
            alle.firstOrNull { !it.kannXwing }?.let { throw HerabstufungNoetig("${it.kontoId} hat keinen X-Wing-Schlüssel") }
        }
        val freigabeId = zufallsId()
        val schluessel = SymmetrischerSchluessel.erzeugen()
        val umschlaege = alle.map { Umschlaege.verpacken(schluessel, freigabeId, VERSION, it, stufe, person, eigenesKonto, xwing) }
        val angelegt = Angelegt.newBuilder().setStufe(stufe)
            .addAllMitglieder(alle.map { Mitglied.newBuilder().setKontoId(it.kontoId).setRolle(Rolle.ROLLE_MITGLIED).build() })
        val erste = operation(freigabeId, null, listOf(Aenderung.newBuilder().setAngelegt(angelegt).build()), schluessel)
        // Die erste Operation merkt sich das Gerät nicht: Fehlt sie, lässt sich die Freigabe gar nicht öffnen.
        server.anlegen(freigabeId, alle.map { it.kontoId }, umschlaege, erste.neu)
        return freigabeId
    }

    /**
     * Holt Umschlag und Log und prüft beides.
     *
     * KRITISCH: Ein Umschlag gilt nur, wenn sich damit die erste Operation öffnen
     * lässt und die Verwaltung ihn erlaubt (Absender Mitglied, klassisch nur nach
     * Herabstufung). Umschläge mit X-Wing kommen zuerst dran.
     *
     * @throws UmschlagUngueltig wenn kein Umschlag passt.
     */
    suspend fun oeffnen(freigabeId: String): GeoeffneteFreigabe {
        val umschlaege = server.umschlaegeHolen(freigabeId)
            .sortedBy { runCatching { Umschlaege.lesen(it).stufe != Stufe.STUFE_XWING }.getOrDefault(true) }
        val log = alleOperationen(freigabeId)
        var letzterFehler: Exception = UmschlagUngueltig("Kein Umschlag für dieses Konto")
        for (u in umschlaege) {
            try {
                val e = Umschlaege.entpacken(u, freigabeId, eigenesKonto, person, buendel, xwing)
                val gelesen = mutableListOf<GeleseneOperation>()
                val nichtLesbar = mutableListOf<AbgelehnteOperation>()
                for (op in log) {
                    try {
                        gelesen += Operationen.oeffnen(op, freigabeId, e.version, e.schluessel, buendel)
                    } catch (f: OperationUngueltig) {
                        if (op.nummer == 1L) throw UmschlagUngueltig("Erste Operation lässt sich nicht öffnen", f)
                        nichtLesbar += AbgelehnteOperation(op.nummer, f.message ?: "nicht lesbar")
                    }
                }
                // KRITISCH (B3-5): Nach einer Lücke oder einem getrennten Verlauf zählt nichts mehr.
                val stoerung = Logpruefung.pruefen(gelesen, Logpruefung.Strom(eigenesKonto, geraet), eigene.laden(freigabeId))
                val gueltig = stoerung?.nummer?.let { n -> gelesen.filter { it.nummer < n } } ?: gelesen
                val verwaltung = Freigabeverwaltung.aus(gueltig)
                verwaltung.pruefeUmschlag(e)
                val abgelehnt = verwaltung.abgelehnt.map { it.nummer }.toSet()
                val inhalt = Freigabeinhalt.aus(gueltig.filter { it.nummer !in abgelehnt })
                return GeoeffneteFreigabe(freigabeId, verwaltung, gelesen, nichtLesbar, e.stufe, stoerung, inhalt, e.schluessel, e.version)
            } catch (f: UmschlagUngueltig) {
                letzterFehler = f
            } catch (f: UmschlagNichtErlaubt) {
                letzterFehler = f
            } catch (f: FreigabeUngueltig) {
                letzterFehler = f
            }
        }
        throw letzterFehler
    }

    /**
     * Nimmt [neu] in die Freigabe auf: Umschlag (X-Wing, wenn beide Seiten es
     * können) und Operation `MitgliedHinzugefuegt` in einem Schritt.
     *
     * @throws HerabstufungNoetig in einer X-Wing-Freigabe ohne vollständige
     *   Herabstufung, wenn [neu] oder dieses Gerät kein X-Wing kann.
     */
    suspend fun aufnehmen(freigabeId: String, neu: Personenbuendel): Long {
        val f = zumSchreiben(freigabeId)
        if (f.verwaltung.istMitglied(neu.kontoId)) throw FreigabeAktionUnzulaessig("${neu.kontoId} ist schon Mitglied")
        val stufe = stufeFuer(f, neu)
        val umschlag = Umschlaege.verpacken(f.schluessel, freigabeId, f.version, neu, stufe, person, eigenesKonto, xwing)
        val m = Mitglied.newBuilder().setKontoId(neu.kontoId).setRolle(Rolle.ROLLE_MITGLIED)
        val op = operation(f, Aenderung.newBuilder().setMitgliedHinzugefuegt(MitgliedHinzugefuegt.newBuilder().setMitglied(m)).build())
        return server.mitgliedHinzufuegen(freigabeId, neu.kontoId, umschlag, op.neu).also { eigene.speichern(freigabeId, op.eigene) }
    }

    /**
     * Beantragt die Herabstufung (E-B3-5). @return ihre operation_id, auf die sich Zustimmungen beziehen.
     *
     * KRITISCH: nur in einer X-Wing-Freigabe, die noch nicht herabgestuft ist;
     * sonst lehnen alle Geräte die Operation ab (Cloud-Test B3b-1).
     */
    suspend fun herabstufen(freigabeId: String): String {
        val f = zumSchreiben(freigabeId)
        if (f.verwaltung.stufe != Stufe.STUFE_XWING) throw FreigabeAktionUnzulaessig("Nur eine X-Wing-Freigabe lässt sich herabstufen")
        if (f.verwaltung.klassischErlaubt) throw FreigabeAktionUnzulaessig("Die Freigabe ist schon herabgestuft")
        val op = operation(f, Aenderung.newBuilder().setHerabgestuft(Herabgestuft.getDefaultInstance()).build())
        senden(freigabeId, op)
        return op.neu.operationId
    }

    /** Stimmt der Herabstufung [herabstufung] (operation_id) zu. */
    suspend fun zustimmen(freigabeId: String, herabstufung: String) {
        val f = zumSchreiben(freigabeId)
        val h = f.verwaltung.herabstufungen.firstOrNull { it.operationId == herabstufung }
            ?: throw FreigabeAktionUnzulaessig("Herabstufung $herabstufung steht nicht im Log")
        if (eigenesKonto !in h.noetig) throw FreigabeAktionUnzulaessig("Bei der Herabstufung war dieses Konto nicht Mitglied")
        val op = operation(f, Aenderung.newBuilder().setZugestimmt(Zugestimmt.newBuilder().setHerabstufung(herabstufung)).build())
        senden(freigabeId, op)
    }

    /**
     * Legt nach vollständiger Herabstufung einen klassischen Umschlag für das
     * Mitglied [fuer] ab (z. B. für dessen älteres Gerät).
     */
    suspend fun klassischAblegen(freigabeId: String, fuer: Personenbuendel) {
        val f = zumSchreiben(freigabeId)
        if (!f.verwaltung.istMitglied(fuer.kontoId)) throw FreigabeAktionUnzulaessig("${fuer.kontoId} ist nicht Mitglied")
        if (!f.verwaltung.klassischErlaubt) throw HerabstufungNoetig("Die Freigabe ist nicht herabgestuft")
        server.umschlagAblegen(freigabeId, Umschlaege.verpacken(f.schluessel, freigabeId, f.version, fuer, Stufe.STUFE_KLASSISCH, person, eigenesKonto, xwing))
    }

    /**
     * Hängt eine Operation mit den inhaltlichen [aenderungen] an (E-B3-7).
     * Verwaltungsänderungen gehen über [aufnehmen], [herabstufen] und [zustimmen].
     *
     * @return Nummer der Operation im Log.
     * @throws LogGestoert bei Lücke oder getrenntem Verlauf.
     */
    suspend fun aendern(freigabeId: String, aenderungen: List<Aenderung>): Long {
        require(aenderungen.isNotEmpty()) { "Keine Änderung" }
        val f = zumSchreiben(freigabeId)
        for (a in aenderungen) {
            if (a.artCase !in INHALT) throw FreigabeAktionUnzulaessig("${a.artCase} ist keine inhaltliche Änderung")
        }
        return senden(freigabeId, operation(f.freigabeId, f, aenderungen, f.schluessel))
    }

    /**
     * Entfernt das Element [elementId] aus [liste]: nennt die Hinzufügungen, die
     * dieses Gerät gerade sieht (E-B3-7). Eine gleichzeitige Hinzufügung bleibt.
     *
     * @throws FreigabeAktionUnzulaessig wenn das Element nicht (mehr) in der Liste ist.
     */
    fun entfernen(f: GeoeffneteFreigabe, liste: String, elementId: String): Aenderung {
        val element = f.inhalt.listen[liste]?.get(elementId)
            ?: throw FreigabeAktionUnzulaessig("Element $elementId ist nicht in der Liste $liste")
        return Aenderung.newBuilder().setElementEntfernt(
            ElementEntfernt.newBuilder().setListe(liste).setElementId(elementId).addAllHinzufuegungen(element.hinzufuegungen.sorted()),
        ).build()
    }

    /** Öffnet die Freigabe zum Schreiben. @throws LogGestoert */
    private suspend fun zumSchreiben(freigabeId: String): GeoeffneteFreigabe {
        val f = oeffnen(freigabeId)
        f.stoerung?.let { throw LogGestoert(it) }
        return f
    }

    private suspend fun senden(freigabeId: String, op: Gebaut): Long =
        server.anhaengen(freigabeId, op.neu).also { eigene.speichern(freigabeId, op.eigene) }

    private fun stufeFuer(f: GeoeffneteFreigabe, neu: Personenbuendel): Stufe = when {
        neu.kannXwing && kannXwing -> Stufe.STUFE_XWING
        f.verwaltung.klassischErlaubt -> Stufe.STUFE_KLASSISCH
        else -> throw HerabstufungNoetig(
            if (!neu.kannXwing) "${neu.kontoId} hat keinen X-Wing-Schlüssel" else "Dieses Gerät kann kein X-Wing",
        )
    }

    private suspend fun alleOperationen(freigabeId: String): List<ServerOperation> {
        val alle = mutableListOf<ServerOperation>()
        var letzte = 0L
        while (true) {
            val teil = server.operationenHolen(freigabeId, letzte + 1)
            if (teil.isEmpty()) return alle
            // KRITISCH: Ein Server, der dieselbe Seite wiederholt oder nie aufhört,
            // soll uns nicht festhalten (wie bei Geraetelog.holen).
            for (o in teil) {
                if (o.nummer <= letzte) throw FreigabeUngueltig("Operation ${o.nummer} kommt nach $letzte")
                letzte = o.nummer
            }
            alle += teil
            if (alle.size > MAX_OPERATIONEN) throw FreigabeUngueltig("mehr als $MAX_OPERATIONEN Operationen")
        }
    }

    private fun operation(f: GeoeffneteFreigabe, aenderung: Aenderung) = operation(f.freigabeId, f, listOf(aenderung), f.schluessel)

    /** Eine gebaute Operation: was zum Server geht und was sich dieses Gerät danach merkt. */
    private class Gebaut(val neu: NeueOperation, val eigene: EigeneOperation)

    /**
     * Baut eine Operation nach E-B3-6: Nummer je Gerät, Vorgänger = letzte
     * bekannte Operation, Uhr nie kleiner als die größte bekannte (HLC, S3).
     *
     * KRITISCH: Die Uhr springt nie zurück, auch wenn die Uhr dieses Geräts
     * nachgeht. Sonst verlöre eine spätere Änderung gegen eine frühere, die das
     * Gerät schon gesehen hat (Last-Writer-Wins).
     */
    private fun operation(
        freigabeId: String,
        f: GeoeffneteFreigabe?,
        aenderungen: List<Aenderung>,
        schluessel: SymmetrischerSchluessel,
    ): Gebaut {
        val bekannt = f?.operationen.orEmpty()
        val groesste = bekannt.map { it.inhalt.uhr }.maxWithOrNull(compareBy<Uhr>({ it.millis }, { it.zaehler }))
        val millis = jetzt()
        val uhr = if (groesste == null || millis > groesste.millis) {
            Uhr.newBuilder().setMillis(millis).setZaehler(0)
        } else {
            Uhr.newBuilder().setMillis(groesste.millis).setZaehler(groesste.zaehler + 1)
        }
        val inhalt = OperationInhalt.newBuilder()
            .setOperationId(zufallsId())
            .setFreigabeId(freigabeId)
            .setSchluesselVersion(f?.version ?: VERSION)
            .setAbsender(eigenesKonto)
            .setGeraet(geraet)
            .setNummer(bekannt.count { it.absender == eigenesKonto && it.inhalt.geraet == geraet } + 1L)
            .setVorgaenger(ByteString.copyFrom(bekannt.lastOrNull()?.hash ?: ByteArray(0)))
            .setUhr(uhr)
            .addAllAenderungen(aenderungen)
            .build()
        return Gebaut(NeueOperation(inhalt.operationId, Operationen.versiegeln(inhalt, person, schluessel)), EigeneOperation(inhalt.nummer, inhalt.operationId))
    }

    /** 128 Bit Zufall als 32 Zeichen 0-9a-f (Freigabe- und Operation-IDs). */
    private fun zufallsId(): String = ByteArray(16).also(zufall::nextBytes).hex()

    private companion object {
        /** Schlüsselversion; bis zur Rotation (B4) immer 1. */
        const val VERSION = 1

        /** So viele Operationen nimmt der Server je Freigabe an (freigaben.proto). */
        const val MAX_OPERATIONEN = 10_000

        /** Was [aendern] annimmt. */
        val INHALT = setOf(Aenderung.ArtCase.FELD_GESETZT, Aenderung.ArtCase.ELEMENT_HINZUGEFUEGT, Aenderung.ArtCase.ELEMENT_ENTFERNT)
    }
}
