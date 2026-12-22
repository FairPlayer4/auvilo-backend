package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.ElementHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.schnittstelle.v1.Umschlag
import com.avlreminder.schnittstelle.v1.UmschlagInhalt
import com.google.protobuf.ByteString
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class FreigabenTest {

    /**
     * Server im Speicher mit den Regeln aus dienst/teilen.go, soweit der Client
     * sie merkt: nur Mitglieder, Umschläge je Empfänger, Log mit fortlaufender Nummer.
     */
    class FalscherServer(private val seitengroesse: Int = 100) : FreigabenServer {
        class F(val mitglieder: MutableList<String>, val umschlaege: MutableList<Umschlag>, val log: MutableList<ServerOperation>)

        val freigaben = mutableMapOf<String, F>()

        /** Das Konto der Sitzung; der Test setzt es vor jedem Aufruf über [als]. */
        var konto = ""

        private fun f(id: String) = freigaben[id]?.takeIf { konto in it.mitglieder } ?: throw FreigabeNichtGefunden(id)

        private fun empfaenger(u: Umschlag) = UmschlagInhalt.parseFrom(u.inhalt).empfaenger

        private fun F.anhaengen(op: NeueOperation): Long {
            log += ServerOperation(log.size + 1L, op.operationId, konto, op.chiffrat)
            return log.size.toLong()
        }

        override suspend fun anlegen(freigabeId: String, mitglieder: List<String>, umschlaege: List<Umschlag>, erste: NeueOperation) {
            check(freigabeId !in freigaben)
            check(mitglieder.first() == konto)
            check(umschlaege.map(::empfaenger) == mitglieder)
            freigaben[freigabeId] = F(mitglieder.toMutableList(), umschlaege.toMutableList(), mutableListOf()).also { it.anhaengen(erste) }
        }

        override suspend fun auflisten() = freigaben.filter { konto in it.value.mitglieder }.map { (id, f) -> FreigabeStand(id, f.mitglieder.toList(), f.log.size.toLong()) }

        override suspend fun mitgliedHinzufuegen(freigabeId: String, kontoId: String, umschlag: Umschlag, operation: NeueOperation): Long {
            val f = f(freigabeId)
            check(empfaenger(umschlag) == kontoId)
            f.mitglieder += kontoId
            f.umschlaege += umschlag
            return f.anhaengen(operation)
        }

        override suspend fun umschlagAblegen(freigabeId: String, umschlag: Umschlag) {
            val f = f(freigabeId)
            check(empfaenger(umschlag) in f.mitglieder)
            f.umschlaege += umschlag
        }

        // Was sich nicht lesen lässt, gibt er mit heraus: Ein manipulierter Server kann alles liefern.
        override suspend fun umschlaegeHolen(freigabeId: String) =
            f(freigabeId).umschlaege.filter { runCatching { empfaenger(it) == konto }.getOrDefault(true) }

        override suspend fun anhaengen(freigabeId: String, operation: NeueOperation) = f(freigabeId).anhaengen(operation)

        /** Ersetzt die ehrliche Antwort beim Holen der Operationen. */
        var gefaelscht: ((ab: Long) -> List<ServerOperation>)? = null

        override suspend fun operationenHolen(freigabeId: String, ab: Long) =
            gefaelscht?.invoke(ab) ?: f(freigabeId).log.filter { it.nummer >= ab }.take(seitengroesse)
    }

    /** Merkt sich die letzte eigene Operation je Freigabe, wie die Ablage eines Geräts. */
    class Merker : EigeneOperationenAblage {
        val letzte = mutableMapOf<String, EigeneOperation>()

        override fun laden(freigabeId: String) = letzte[freigabeId]

        override fun speichern(freigabeId: String, letzte: EigeneOperation) {
            this.letzte[freigabeId] = letzte
        }
    }

    private val server = FalscherServer(seitengroesse = 2)
    private val merker = mutableMapOf<String, Merker>()
    private val anna = Testperson(KONTO_ANNA, mitXwing = true)
    private val ben = Testperson(KONTO_BEN, mitXwing = true)
    private val carl = Testperson(KONTO_CARL, mitXwing = false)
    private val alle = listOf(anna, ben, carl).associateBy { it.konto }
    private var uhr = 1_000L

    /** Die Freigaben-Abläufe von [p] auf dem Gerät [geraet]; jeder kennt jeden als Kontakt. */
    private fun von(p: Testperson, geraet: String = "1", xwing: XwingVerfahren? = p.xwing) =
        Freigaben(p.konto, "${p.konto}-$geraet", p.schluessel, p.buendel, server, merker.getOrPut("${p.konto}-$geraet", ::Merker), { alle[it]?.buendel }, xwing, { uhr })

    /** Führt [block] als [p] auf dem Gerät [geraet] aus (Sitzung beim Server). */
    private fun <T> als(p: Testperson, geraet: String = "1", block: suspend Freigaben.() -> T): T = runBlocking {
        server.konto = p.konto
        von(p, geraet).block()
    }

    private val feld = Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad("titel")).build()

    @Test
    fun `Anna legt mit Ben eine X-Wing-Freigabe an, beide schreiben`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        assertEquals(2L, als(ben) { aendern(id, listOf(feld)) })
        assertEquals(3L, als(anna) { aendern(id, listOf(feld)) })

        val f = als(ben) { oeffnen(id) }
        assertEquals(Stufe.STUFE_XWING, f.eigeneStufe)
        assertEquals(Stufe.STUFE_XWING, f.verwaltung.stufe)
        assertEquals(listOf(KONTO_ANNA, KONTO_BEN), f.verwaltung.mitglieder)
        assertEquals(listOf(1L, 2L, 3L), f.operationen.map { it.nummer })
        assertEquals(listOf(id), als(ben) { auflisten() }.map { it.freigabeId })
    }

    @Test
    fun `Operationen zählen je Gerät, verketten und haben eine steigende Uhr`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        uhr = 500 // Die Uhr von Bens Gerät geht nach.
        als(ben) { aendern(id, listOf(feld)) }
        uhr = 2_000
        als(anna) { aendern(id, listOf(feld)) }
        als(anna, "2") { aendern(id, listOf(feld)) }

        val f = als(anna) { oeffnen(id) }
        assertEquals(null, f.stoerung)
        val ops = f.operationen
        assertEquals(listOf("$KONTO_ANNA-1", "$KONTO_BEN-1", "$KONTO_ANNA-1", "$KONTO_ANNA-2"), ops.map { it.inhalt.geraet })
        assertEquals(listOf(1L, 1L, 2L, 1L), ops.map { it.inhalt.nummer })
        assertEquals(0, ops[0].inhalt.vorgaenger.size())
        for (i in 1 until ops.size) assertArrayEquals(ops[i - 1].hash, ops[i].inhalt.vorgaenger.toByteArray())
        assertEquals(listOf(1_000L to 0, 1_000L to 1, 2_000L to 0, 2_000L to 1), ops.map { it.inhalt.uhr.millis to it.inhalt.uhr.zaehler })
    }

    @Test
    fun `klassische Freigabe mit Carl ohne X-Wing`() {
        val id = als(anna) { anlegen(listOf(carl.buendel), Stufe.STUFE_KLASSISCH) }
        assertEquals(Stufe.STUFE_KLASSISCH, als(carl) { oeffnen(id) }.eigeneStufe)
    }

    @Test
    fun `X-Wing-Freigabe mit Carl ohne X-Wing braucht eine Herabstufung`() {
        assertThrows<HerabstufungNoetig> { als(anna) { anlegen(listOf(ben.buendel, carl.buendel), Stufe.STUFE_XWING) } }
        assertTrue(server.freigaben.isEmpty())
    }

    @Test
    fun `Carl kann keine X-Wing-Freigabe anlegen`() {
        assertThrows<HerabstufungNoetig> { als(carl) { anlegen(listOf(anna.buendel), Stufe.STUFE_XWING) } }
    }

    @Test
    fun `Carl kommt erst nach Herabstufung und Zustimmung aller dazu`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        assertThrows<HerabstufungNoetig> { als(anna) { aufnehmen(id, carl.buendel) } }

        val herab = als(anna) { herabstufen(id) }
        // Bens Zustimmung fehlt noch.
        assertThrows<HerabstufungNoetig> { als(anna) { aufnehmen(id, carl.buendel) } }
        als(ben) { zustimmen(id, herab) }
        als(anna) { aufnehmen(id, carl.buendel) }

        val f = als(carl) { oeffnen(id) }
        assertEquals(Stufe.STUFE_KLASSISCH, f.eigeneStufe)
        assertEquals(listOf(KONTO_ANNA, KONTO_BEN, KONTO_CARL), f.verwaltung.mitglieder)
        // Ben und Anna lesen weiter mit X-Wing.
        assertEquals(Stufe.STUFE_XWING, als(ben) { oeffnen(id) }.eigeneStufe)
    }

    @Test
    fun `Mitglied mit X-Wing wird auch in klassischer Freigabe mit X-Wing aufgenommen`() {
        val id = als(anna) { anlegen(listOf(carl.buendel), Stufe.STUFE_KLASSISCH) }
        als(anna) { aufnehmen(id, ben.buendel) }
        assertEquals(Stufe.STUFE_XWING, als(ben) { oeffnen(id) }.eigeneStufe)
    }

    @Test
    fun `klassischer Umschlag für ein älteres Gerät nur nach Herabstufung`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        assertThrows<HerabstufungNoetig> { als(anna) { klassischAblegen(id, ben.buendel) } }
        val herab = als(anna) { herabstufen(id) }
        als(ben) { zustimmen(id, herab) }
        als(anna) { klassischAblegen(id, ben.buendel) }
        // Bens älteres Gerät: derselbe Personenschlüssel, aber kein X-Wing.
        server.konto = KONTO_BEN
        val f = runBlocking { von(ben, "alt", xwing = null).oeffnen(id) }
        assertEquals(Stufe.STUFE_KLASSISCH, f.eigeneStufe)
    }

    // KRITISCH (E-B3-5): Ben legt ohne Herabstufung einen klassischen Umschlag für
    // Carl ab und trägt ihn beim Server ein. Carl nimmt ihn nicht an.
    @Test
    fun `Carl lehnt klassischen Umschlag ohne Herabstufung ab`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val schluessel = als(ben) { oeffnen(id) }.schluessel
        server.freigaben.getValue(id).mitglieder += KONTO_CARL
        server.freigaben.getValue(id).umschlaege +=
            Umschlaege.verpacken(schluessel, id, 1, carl.buendel, Stufe.STUFE_KLASSISCH, ben.schluessel, KONTO_BEN, null)
        assertThrows<UmschlagNichtErlaubt> { als(carl) { oeffnen(id) } }
    }

    // KRITISCH: Ein Umschlag mit einem anderen Schlüssel (z. B. von Ben, um Anna
    // eine eigene Fassung unterzuschieben) gilt nicht: Die erste Operation geht
    // damit nicht auf.
    @Test
    fun `lehnt Umschlag mit fremdem Schlüssel ab`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val f = server.freigaben.getValue(id)
        f.umschlaege.clear()
        f.umschlaege += Umschlaege.verpacken(SymmetrischerSchluessel.erzeugen(), id, 1, anna.buendel, Stufe.STUFE_XWING, ben.schluessel, KONTO_BEN, ben.xwing)
        assertThrows<UmschlagUngueltig> { als(anna) { oeffnen(id) } }
    }

    @Test
    fun `nimmt den X-Wing-Umschlag, auch wenn ein kaputter davor liegt`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val f = server.freigaben.getValue(id)
        val kaputt = Umschlag.newBuilder().setInhalt(ByteString.copyFrom(byteArrayOf(0x0a, 0x7f))).build()
        f.umschlaege.add(0, kaputt)
        assertEquals(Stufe.STUFE_XWING, als(ben) { oeffnen(id) }.eigeneStufe)
    }

    @Test
    fun `ohne Umschlag lässt sich nichts öffnen`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        server.freigaben.getValue(id).umschlaege.clear()
        assertThrows<UmschlagUngueltig> { als(ben) { oeffnen(id) } }
    }

    @Test
    fun `Nicht-Mitglied bekommt nicht gefunden`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        assertThrows<FreigabeNichtGefunden> { als(carl) { oeffnen(id) } }
    }

    @Test
    fun `unlesbare Operation zählt nicht, der Rest bleibt`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        server.konto = KONTO_BEN
        runBlocking { server.anhaengen(id, NeueOperation("f".repeat(32), byteArrayOf(1, 2, 3))) }
        als(ben) { aendern(id, listOf(feld)) }

        val f = als(anna) { oeffnen(id) }
        assertEquals(listOf(1L, 3L), f.operationen.map { it.nummer })
        assertEquals(listOf(2L), f.nichtLesbar.map { it.nummer })
    }

    // KRITISCH (E-B3-4): Ein Nicht-Mitglied, das der Server ins Log schreiben
    // lässt, nimmt niemanden auf; es zählt nur das signierte Log.
    @Test
    fun `Operation eines Nicht-Mitglieds zählt nicht`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val schluessel = als(anna) { oeffnen(id) }.schluessel
        val vorgaenger = ByteString.copyFrom(als(anna) { oeffnen(id) }.operationen.last().hash)
        val inhalt = OperationInhalt.newBuilder().setOperationId("c".repeat(32)).setFreigabeId(id).setSchluesselVersion(1)
            .setAbsender(KONTO_CARL).setNummer(1).setVorgaenger(vorgaenger).addAenderungen(FreigabeverwaltungTest.hinzu(KONTO_CARL))
            .addAenderungen(setze("titel", "von Carl")).build()
        server.freigaben.getValue(id).log += ServerOperation(2, inhalt.operationId, KONTO_CARL, Operationen.versiegeln(inhalt, carl.schluessel, schluessel))

        val f = als(anna) { oeffnen(id) }
        assertEquals(listOf(KONTO_ANNA, KONTO_BEN), f.verwaltung.mitglieder)
        assertEquals(listOf(2L), f.verwaltung.abgelehnt.map { it.nummer })
        assertEquals(null, f.feld("titel"))
    }

    @Test
    fun `erste Operation von jemand anderem macht die Freigabe ungültig`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val f = server.freigaben.getValue(id)
        val erste = f.log.first()
        // Ben ersetzt die erste Operation durch eine eigene ohne Angelegt.
        val schluessel = als(ben) { oeffnen(id) }.schluessel
        val inhalt = OperationInhalt.newBuilder().setOperationId(erste.operationId).setFreigabeId(id).setSchluesselVersion(1)
            .setAbsender(KONTO_BEN).setNummer(1).addAenderungen(feld).build()
        f.log[0] = ServerOperation(1, erste.operationId, KONTO_BEN, Operationen.versiegeln(inhalt, ben.schluessel, schluessel))
        assertThrows<FreigabeUngueltig> { als(anna) { oeffnen(id) } }
    }

    /**
     * Eine Aktion, die die Regeln der [Freigabeverwaltung] verletzt. [vorbereiten]
     * legt die Freigabe an und gibt ihre ID zurück; [versuch] muss mit
     * [FreigabeAktionUnzulaessig] scheitern, ohne etwas beim Server abzulegen,
     * und [grund] nennen (eine klassische Freigabe ist auch „schon herabgestuft“).
     */
    class Unzulaessig(
        private val name: String,
        val grund: String,
        val vorbereiten: FreigabenTest.() -> String,
        val versuch: FreigabenTest.(String) -> Unit,
    ) {
        override fun toString() = name
    }

    // KRITISCH (E-B3-5): Was die anderen Geräte ablehnen würden, sendet der Client
    // gar nicht erst. Gefunden im Cloud-Test B3b-1: Eine klassische Freigabe
    // ließ sich herabstufen, die Operation stand danach abgelehnt im Log.
    @ParameterizedTest
    @MethodSource("unzulaessigeAktionen")
    fun `lehnt unzulässige Aktion ab, bevor sie zum Server geht`(fall: Unzulaessig) {
        val id = fall.vorbereiten(this)
        val vorher = server.freigaben.getValue(id).let { it.log.size to it.umschlaege.size }
        val e = assertThrows<FreigabeAktionUnzulaessig> { fall.versuch(this, id) }
        assertTrue(e.message!!.contains(fall.grund), "Grund: ${e.message}")
        assertEquals(vorher, server.freigaben.getValue(id).let { it.log.size to it.umschlaege.size })
    }

    private fun xwingMitBen() = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }

    companion object {
        @JvmStatic
        fun unzulaessigeAktionen() = listOf(
            Unzulaessig("herabstufen einer klassischen Freigabe", "Nur eine X-Wing-Freigabe", { als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_KLASSISCH) } }) {
                als(anna) { herabstufen(it) }
            },
            Unzulaessig("herabstufen einer schon herabgestuften Freigabe", "schon herabgestuft", {
                xwingMitBen().also { id ->
                    // Erst herabstufen, dann zustimmen: als() wechselt die Sitzung beim Server.
                    val herab = als(anna) { herabstufen(id) }
                    als(ben) { zustimmen(id, herab) }
                }
            }) { als(ben) { herabstufen(it) } },
            Unzulaessig("zustimmen ohne Herabstufung im Log", "nicht im Log", { xwingMitBen() }) { als(ben) { zustimmen(it, "0".repeat(32)) } },
            Unzulaessig("zustimmen zu einer Operation, die keine Herabstufung ist", "nicht im Log", { xwingMitBen() }) {
                val erste = als(ben) { oeffnen(it) }.operationen.first().operationId
                als(ben) { zustimmen(it, erste) }
            },
            // Carl kam erst nach der Herabstufung dazu; für sie zählt er nicht.
            Unzulaessig("zustimmen, wer bei der Herabstufung nicht Mitglied war", "nicht Mitglied", {
                xwingMitBen().also { id ->
                    val herab = als(anna) { herabstufen(id) }
                    als(ben) { zustimmen(id, herab) }
                    als(anna) { aufnehmen(id, carl.buendel) }
                    letzteHerabstufung = herab
                }
            }) { als(carl) { zustimmen(it, letzteHerabstufung) } },
            Unzulaessig("aufnehmen eines Mitglieds", "schon Mitglied", { xwingMitBen() }) { als(anna) { aufnehmen(it, ben.buendel) } },
            Unzulaessig("klassischer Umschlag für ein Nicht-Mitglied", "ist nicht Mitglied", { als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_KLASSISCH) } }) {
                als(anna) { klassischAblegen(it, carl.buendel) }
            },
            Unzulaessig("Verwaltungsänderung über aendern", "keine inhaltliche Änderung", { xwingMitBen() }) {
                als(anna) { aendern(it, listOf(FreigabeverwaltungTest.hinzu(KONTO_CARL))) }
            },
            Unzulaessig("entfernen eines Elements, das nicht in der Liste ist", "nicht in der Liste", { xwingMitBen() }) {
                als(anna) { aendern(it, listOf(entfernen(oeffnen(it), "punkte", "x"))) }
            },
        )

        @JvmStatic
        fun schreibwege() = listOf(
            GestoertesSchreiben("aendern") { als(anna) { aendern(it, listOf(feld)) } },
            GestoertesSchreiben("aufnehmen") { als(anna) { aufnehmen(it, carl.buendel) } },
            GestoertesSchreiben("herabstufen") { als(anna) { herabstufen(it) } },
            GestoertesSchreiben("zustimmen") { als(anna) { zustimmen(it, letzteHerabstufung) } },
            GestoertesSchreiben("klassischAblegen") { als(anna) { klassischAblegen(it, ben.buendel) } },
        )
    }

    private var letzteHerabstufung = ""

    @Test
    fun `anlegen lehnt doppeltes Mitglied ab`() {
        assertThrows<FreigabeAktionUnzulaessig> { als(anna) { anlegen(listOf(ben.buendel, ben.buendel), Stufe.STUFE_KLASSISCH) } }
        assertTrue(server.freigaben.isEmpty())
    }

    @Test
    fun `erste Operation ist von Anna und legt die Freigabe an`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val erste = als(ben) { oeffnen(id) }.operationen.first()
        assertEquals(KONTO_ANNA, erste.absender)
        assertEquals(Aenderung.ArtCase.ANGELEGT, erste.inhalt.aenderungenList.single().artCase)
    }

    // --- B3c: Log-Prüfung und Inhalt ---------------------------------------

    private fun hinzu(element: String, wert: String): Aenderung = Aenderung.newBuilder()
        .setElementHinzugefuegt(ElementHinzugefuegt.newBuilder().setListe("punkte").setElementId(element).setWert(ByteString.copyFromUtf8(wert)))
        .build()

    private fun setze(pfad: String, wert: String): Aenderung =
        Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad(pfad).setWert(ByteString.copyFromUtf8(wert))).build()

    private fun GeoeffneteFreigabe.feld(pfad: String) = inhalt.felder[pfad]?.wert?.toString(Charsets.UTF_8)

    private fun GeoeffneteFreigabe.punkte() = inhalt.listen["punkte"].orEmpty().mapValues { it.value.wert.toString(Charsets.UTF_8) }

    @Test
    fun `beide sehen denselben gemischten Inhalt`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_KLASSISCH) }
        als(anna) { aendern(id, listOf(setze("titel", "Müll"), hinzu("a", "gelb"))) }
        uhr = 2_000
        als(ben) { aendern(id, listOf(setze("titel", "Müll raus"), hinzu("b", "blau"))) }
        als(anna) { aendern(id, listOf(entfernen(oeffnen(id), "punkte", "a"))) }

        for (p in listOf(anna, ben)) {
            val f = als(p) { oeffnen(id) }
            assertEquals("Müll raus", f.feld("titel"))
            assertEquals(mapOf("b" to "blau"), f.punkte())
        }
    }

    // KRITISCH (E-B3-7): Anna entfernt „a“, während Ben es gleichzeitig neu
    // hinzufügt. Annas Entfernen kannte Bens Hinzufügung nicht; „a“ bleibt.
    @Test
    fun `gleichzeitiges Hinzufügen überlebt das Entfernen`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_KLASSISCH) }
        als(ben) { aendern(id, listOf(hinzu("a", "alt"))) }
        val annasSicht = als(anna) { oeffnen(id) }
        als(ben) { aendern(id, listOf(hinzu("a", "neu"))) }
        als(anna) { aendern(id, listOf(entfernen(annasSicht, "punkte", "a"))) }

        assertEquals(mapOf("a" to "neu"), als(anna) { oeffnen(id) }.punkte())
    }

    // KRITISCH (B3-5): Der Server lässt Annas letzte Operation weg. Ben merkt
    // das nicht (sie könnte noch unterwegs sein), aber Anna: Ihr Gerät weiß, was
    // der Server angenommen hat, und schreibt nicht weiter.
    @Test
    fun `Anna merkt, wenn der Server ihre eigene Operation weglässt`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_KLASSISCH) }
        als(anna) { aendern(id, listOf(setze("titel", "abgesagt"))) }
        val log = server.freigaben.getValue(id).log
        log.removeAt(log.lastIndex)

        val f = als(anna) { oeffnen(id) }
        val stoerung = f.stoerung!!
        assertTrue(stoerung.grund.contains("fehlt im Log"), stoerung.grund)
        assertEquals(null, als(ben) { oeffnen(id) }.stoerung)
        assertThrows<LogGestoert> { als(anna) { aendern(id, listOf(feld)) } }
        assertEquals(1, log.size)
    }

    // KRITISCH (B3-5): Der Server vertauscht Annas und Bens Operation. Bens nennt
    // Annas als Vorgänger, die jetzt dahinter steht. Ab da zählt nichts mehr.
    @Test
    fun `vertauschte Operationen stören das Log, ab dort zählt nichts`() {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_KLASSISCH) }
        als(anna) { aendern(id, listOf(setze("titel", "A"))) }
        als(ben) { aendern(id, listOf(setze("titel", "B"))) }
        val log = server.freigaben.getValue(id).log
        val (a, b) = log[1] to log[2]
        log[1] = ServerOperation(2, b.operationId, b.absender, b.chiffrat)
        log[2] = ServerOperation(3, a.operationId, a.absender, a.chiffrat)

        val f = als(ben) { oeffnen(id) }
        assertEquals(2L, f.stoerung?.nummer)
        assertEquals(null, f.feld("titel"))
        assertEquals(3, f.operationen.size)
    }

    // KRITISCH: Das Holen endet immer. Sonst hinge der Abgleich für alle Freigaben.
    @ParameterizedTest
    @ValueSource(strings = ["wiederholt dieselbe Seite", "hört nie auf"])
    fun `lehnt einen Server ab, der beim Holen nicht fertig wird`(fall: String) {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        val log = server.freigaben.getValue(id).log.toList()
        var abrufe = 0
        server.gefaelscht = { ab ->
            check(++abrufe < 1_000) { "holt endlos" }
            if (fall == "hört nie auf") List(100) { log.single().run { ServerOperation(ab + it, operationId, absender, chiffrat) } } else log
        }
        assertThrows<FreigabeUngueltig> { als(ben) { oeffnen(id) } }
    }

    class GestoertesSchreiben(private val name: String, val versuch: FreigabenTest.(String) -> Unit) {
        override fun toString() = name
    }

    // KRITISCH (E-B3-6): In ein gestörtes Log schreibt das Gerät nichts mehr,
    // über keinen Weg, bis es wieder passt.
    @ParameterizedTest
    @MethodSource("schreibwege")
    fun `schreibt nicht in ein gestörtes Log`(fall: GestoertesSchreiben) {
        val id = als(anna) { anlegen(listOf(ben.buendel), Stufe.STUFE_XWING) }
        letzteHerabstufung = als(anna) { herabstufen(id) }
        als(anna) { aendern(id, listOf(feld)) }
        val f = server.freigaben.getValue(id)
        f.log.removeAt(f.log.lastIndex)
        val vorher = f.log.size to f.umschlaege.size

        assertThrows<LogGestoert> { fall.versuch(this, id) }
        assertEquals(vorher, f.log.size to f.umschlaege.size)
    }
}
