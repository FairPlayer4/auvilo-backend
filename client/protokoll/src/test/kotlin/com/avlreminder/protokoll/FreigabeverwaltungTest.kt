package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.Angelegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.Herabgestuft
import com.avlreminder.protokoll.inhalt.v1.Mitglied
import com.avlreminder.protokoll.inhalt.v1.MitgliedHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.protokoll.inhalt.v1.Rolle
import com.avlreminder.protokoll.inhalt.v1.Zugestimmt
import com.avlreminder.schnittstelle.v1.Stufe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/** Regeln aus E-B3-4 und E-B3-5, nur über das (schon geprüfte) Log. */
class FreigabeverwaltungTest {
    companion object {
        const val A = KONTO_ANNA
        const val B = KONTO_BEN
        const val C = KONTO_CARL

        fun mitglied(k: String, rolle: Rolle = Rolle.ROLLE_MITGLIED): Mitglied = Mitglied.newBuilder().setKontoId(k).setRolle(rolle).build()

        fun angelegt(stufe: Stufe, vararg mitglieder: String): Aenderung =
            Aenderung.newBuilder().setAngelegt(Angelegt.newBuilder().setStufe(stufe).addAllMitglieder(mitglieder.map { mitglied(it) })).build()

        fun hinzu(k: String): Aenderung = Aenderung.newBuilder().setMitgliedHinzugefuegt(MitgliedHinzugefuegt.newBuilder().setMitglied(mitglied(k))).build()

        val herab: Aenderung = Aenderung.newBuilder().setHerabgestuft(Herabgestuft.getDefaultInstance()).build()

        fun zu(herabstufung: String): Aenderung = Aenderung.newBuilder().setZugestimmt(Zugestimmt.newBuilder().setHerabstufung(herabstufung)).build()

        val feld: Aenderung = Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad("titel")).build()

        /** Ein Log: Operation i hat Nummer i+1 und ID "op<i+1>". */
        fun log(vararg ops: Pair<String, List<Aenderung>>): List<GeleseneOperation> = ops.mapIndexed { i, (absender, aenderungen) ->
            val inhalt = OperationInhalt.newBuilder().setOperationId("op${i + 1}").setFreigabeId(FREIGABE).setSchluesselVersion(1)
                .setAbsender(absender).addAllAenderungen(aenderungen).build()
            GeleseneOperation(i + 1L, inhalt, ByteArray(32))
        }

        infix fun String.macht(a: Aenderung) = this to listOf(a)

        val xwingAB = A macht angelegt(Stufe.STUFE_XWING, A, B)
        val xwingABC = A macht angelegt(Stufe.STUFE_XWING, A, B, C)

        class Fall(private val name: String, val log: List<GeleseneOperation>, val klassisch: Boolean, val abgelehnt: List<Long> = emptyList()) {
            override fun toString() = name
        }

        @JvmStatic
        fun herabstufungen() = listOf(
            Fall("X-Wing ohne Herabstufung", log(xwingAB), klassisch = false),
            Fall("klassisch angelegt", log(A macht angelegt(Stufe.STUFE_KLASSISCH, A, B)), klassisch = true),
            Fall("Herabstufung von Anna, Ben stimmt zu", log(xwingAB, A macht herab, B macht zu("op2")), klassisch = true),
            Fall("Herabstufung allein reicht nicht", log(xwingAB, A macht herab), klassisch = false),
            // KRITISCH (E-B3-5): fehlende Zustimmung.
            Fall("fehlende Zustimmung von Carl", log(xwingABC, A macht herab, B macht zu("op2")), klassisch = false),
            Fall("alle drei", log(xwingABC, A macht herab, B macht zu("op2"), C macht zu("op2")), klassisch = true),
            // KRITISCH: Zustimmung eines Nicht-Mitglieds.
            Fall("Zustimmung eines Nicht-Mitglieds", log(xwingAB, A macht herab, C macht zu("op2")), klassisch = false, abgelehnt = listOf(3)),
            // KRITISCH: Zustimmung vor der Herabstufung (sie bezieht sich auf eine spätere Operation).
            Fall("Zustimmung vor der Herabstufung", log(xwingAB, B macht zu("op3"), A macht herab), klassisch = false, abgelehnt = listOf(2)),
            Fall("Zustimmung zu etwas anderem als einer Herabstufung", log(xwingAB, A macht feld, B macht zu("op2")), klassisch = false, abgelehnt = listOf(3)),
            // Wer erst nach der Herabstufung dazukommt, zählt dafür nicht.
            Fall("später Aufgenommener stimmt statt Ben zu", log(xwingAB, A macht herab, A macht hinzu(C), C macht zu("op2")), klassisch = false, abgelehnt = listOf(4)),
            Fall("später Aufgenommener ist nicht nötig", log(xwingAB, A macht herab, A macht hinzu(C), B macht zu("op2")), klassisch = true),
            Fall("Herabstufen in einer klassischen Freigabe", log(A macht angelegt(Stufe.STUFE_KLASSISCH, A, B), A macht herab), klassisch = true, abgelehnt = listOf(2)),
            Fall("Herabstufung durch ein Nicht-Mitglied", log(xwingAB, C macht herab, B macht zu("op2"), A macht zu("op2")), klassisch = false, abgelehnt = listOf(2, 3, 4)),
            Fall("zweite Herabstufung nach einer vollständigen", log(xwingAB, A macht herab, B macht zu("op2"), A macht herab), klassisch = true, abgelehnt = listOf(4)),
            Fall("neue Herabstufung nach einer offenen", log(xwingAB, A macht herab, B macht herab, A macht zu("op3")), klassisch = true),
            // Zustimmungen zählen nur für ihre eigene Herabstufung.
            Fall("Zustimmungen zu zwei offenen Herabstufungen", log(xwingABC, A macht herab, B macht herab, B macht zu("op2"), C macht zu("op3")), klassisch = false),
        )

        class Ungueltig(private val name: String, val log: List<GeleseneOperation>) {
            override fun toString() = name
        }

        private fun ab(n: Long, ops: List<GeleseneOperation>) = ops.map { GeleseneOperation(it.nummer + n, it.inhalt, it.hash) }

        @JvmStatic
        fun ungueltig() = listOf(
            Ungueltig("leeres Log", emptyList()),
            Ungueltig("Log beginnt nicht mit 1", ab(1, log(xwingAB))),
            Ungueltig("erste Operation ohne Angelegt", log(A macht feld)),
            Ungueltig("Angelegt nicht zuerst", log(A to listOf(feld, angelegt(Stufe.STUFE_XWING, A, B)))),
            Ungueltig("ohne Stufe", log(A macht angelegt(Stufe.STUFE_UNSPECIFIED, A, B))),
            Ungueltig("Mitglied doppelt", log(A macht angelegt(Stufe.STUFE_XWING, A, B, B))),
            Ungueltig("wer anlegt, ist nicht Mitglied", log(C macht angelegt(Stufe.STUFE_XWING, A, B))),
            Ungueltig("Rolle fehlt", log(A to listOf(Aenderung.newBuilder().setAngelegt(Angelegt.newBuilder().setStufe(Stufe.STUFE_XWING).addMitglieder(mitglied(A)).addMitglieder(mitglied(B, Rolle.ROLLE_UNSPECIFIED))).build()))),
            Ungueltig("zweimal Angelegt in der ersten Operation", log(A to listOf(angelegt(Stufe.STUFE_XWING, A), angelegt(Stufe.STUFE_KLASSISCH, A)))),
            Ungueltig("erste Operation stimmt einer fremden Herabstufung zu", log(A to listOf(angelegt(Stufe.STUFE_XWING, A, B), zu("op9")))),
        )
    }

    @ParameterizedTest
    @MethodSource("herabstufungen")
    fun `klassische Umschläge nur nach vollständiger Herabstufung`(fall: Fall) {
        val v = Freigabeverwaltung.aus(fall.log)
        assertEquals(fall.klassisch, v.klassischErlaubt)
        assertEquals(fall.abgelehnt, v.abgelehnt.map { it.nummer })
    }

    @ParameterizedTest
    @MethodSource("ungueltig")
    fun `lehnt Freigabe ab`(fall: Ungueltig) {
        assertThrows<FreigabeUngueltig> { Freigabeverwaltung.aus(fall.log) }
    }

    @Test
    fun `Mitglieder kommen aus dem Log`() {
        val v = Freigabeverwaltung.aus(log(xwingAB, B macht hinzu(C), A macht feld))
        assertEquals(Stufe.STUFE_XWING, v.stufe)
        assertEquals(listOf(A, B, C), v.mitglieder)
        assertEquals(emptyList<AbgelehnteOperation>(), v.abgelehnt)
    }

    @Test
    fun `Nicht-Mitglied kann niemanden aufnehmen`() {
        val v = Freigabeverwaltung.aus(log(xwingAB, C macht hinzu(C)))
        assertFalse(v.istMitglied(C))
        assertEquals(listOf(2L), v.abgelehnt.map { it.nummer })
    }

    @Test
    fun `Mitglied doppelt aufnehmen zählt nicht`() {
        val v = Freigabeverwaltung.aus(log(xwingAB, A macht hinzu(B)))
        assertEquals(listOf(A, B), v.mitglieder)
        assertEquals(listOf(2L), v.abgelehnt.map { it.nummer })
    }

    @Test
    fun `Operation mit einer unerlaubten Änderung zählt ganz nicht`() {
        // Carl aufnehmen und ein zweites Angelegt: Carl kommt nicht dazu.
        val v = Freigabeverwaltung.aus(log(xwingAB, A to listOf(hinzu(C), angelegt(Stufe.STUFE_KLASSISCH, A))))
        assertEquals(listOf(A, B), v.mitglieder)
        assertEquals(Stufe.STUFE_XWING, v.stufe)
        assertEquals(listOf(2L), v.abgelehnt.map { it.nummer })
    }

    @Test
    fun `Operation ohne Änderung zählt nicht`() {
        val v = Freigabeverwaltung.aus(log(xwingAB, A to emptyList()))
        assertEquals(listOf(2L), v.abgelehnt.map { it.nummer })
    }

    @Test
    fun `Herabstufung nennt, wer noch zustimmen muss`() {
        val h = Freigabeverwaltung.aus(log(xwingABC, B macht herab, C macht zu("op2"))).herabstufungen.single()
        assertEquals("op2", h.operationId)
        assertEquals(setOf(A), h.fehlt)
        assertFalse(h.vollstaendig)
    }

    // --- Umschläge (E-B3-5) ------------------------------------------------

    private val schluessel = SymmetrischerSchluessel.erzeugen()

    private fun umschlag(stufe: Stufe, absender: String = A) = EntpackterUmschlag(schluessel, 1, stufe, absender)

    @Test
    fun `X-Wing-Umschlag eines Mitglieds gilt`() {
        assertDoesNotThrow { Freigabeverwaltung.aus(log(xwingAB)).pruefeUmschlag(umschlag(Stufe.STUFE_XWING)) }
    }

    @Test
    fun `klassischer Umschlag nach vollständiger Herabstufung gilt`() {
        val v = Freigabeverwaltung.aus(log(xwingAB, A macht herab, B macht zu("op2")))
        assertDoesNotThrow { v.pruefeUmschlag(umschlag(Stufe.STUFE_KLASSISCH)) }
    }

    // KRITISCH (E-B3-5): klassischer Umschlag ohne Herabstufung.
    @Test
    fun `lehnt klassischen Umschlag in X-Wing-Freigabe ohne Herabstufung ab`() {
        assertThrows<UmschlagNichtErlaubt> { Freigabeverwaltung.aus(log(xwingAB)).pruefeUmschlag(umschlag(Stufe.STUFE_KLASSISCH)) }
    }

    @Test
    fun `lehnt klassischen Umschlag bei unvollständiger Herabstufung ab`() {
        val v = Freigabeverwaltung.aus(log(xwingABC, A macht herab, B macht zu("op2")))
        assertThrows<UmschlagNichtErlaubt> { v.pruefeUmschlag(umschlag(Stufe.STUFE_KLASSISCH)) }
    }

    @Test
    fun `lehnt Umschlag eines Nicht-Mitglieds ab`() {
        assertThrows<UmschlagNichtErlaubt> { Freigabeverwaltung.aus(log(xwingAB)).pruefeUmschlag(umschlag(Stufe.STUFE_XWING, absender = C)) }
    }

    @Test
    fun `klassische Freigabe erlaubt klassische Umschläge`() {
        val v = Freigabeverwaltung.aus(log(A macht angelegt(Stufe.STUFE_KLASSISCH, A, B)))
        assertTrue(v.klassischErlaubt)
        assertDoesNotThrow { v.pruefeUmschlag(umschlag(Stufe.STUFE_KLASSISCH)) }
    }
}
