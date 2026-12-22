package com.avlreminder.testclient

import com.avlreminder.protokoll.EigeneOperation
import com.avlreminder.protokoll.GespeicherterKontakt
import com.avlreminder.protokoll.Logstand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

class AblageTest {

    @TempDir
    lateinit var ordner: File

    data class Fall(val name: String, val datei: String, val lesen: (Ablage) -> Any?) {
        override fun toString() = name
    }

    // KRITISCH: Was im Terminal landet, geht in den Gesprächsverlauf (CLAUDE.md).
    // Eine kaputte oder fremde Datei darf ihren Inhalt (Token, Schlüssel) nicht
    // über die Fehlermeldung oder eine Ursache mit Stacktrace verraten.
    @ParameterizedTest(name = "{0}")
    @MethodSource("faelle")
    fun `kaputte Datei meldet sich ohne ihren Inhalt`(fall: Fall) {
        // Ein unbekanntes Feld (andere Version) und ein Wert, der nicht passt.
        File(ordner, fall.datei).writeText("""{"kontoId":"k","neuesFeld":"$GEHEIM","token":"$GEHEIM","zaehler":"$GEHEIM"}""")
        val e = assertThrows(Bedienfehler::class.java) { val _ = fall.lesen(Ablage(ordner)) }
        assertFalse(e.message!!.contains(GEHEIM), "Meldung zitiert die Datei: ${e.message}")
        assertNull(e.cause, "Ursache würde mit Stacktrace ausgegeben")
        assertTrue(e.message!!.contains(fall.datei), "Meldung nennt die Datei nicht: ${e.message}")
    }

    // Gegenprobe: Eine gültige Datei liest die Ablage weiter.
    @Test
    fun `gültige Sitzung wird gelesen`() {
        val ablage = Ablage(ordner)
        val sitzung = GespeicherteSitzung("k", "g", "t", 1_800_000_000)
        ablage.speichereSitzung("handy", sitzung)
        assertEquals(sitzung, ablage.sitzung("handy"))
    }

    @Test
    fun `Kontakte und Log-Stand werden gelesen, wie sie gespeichert wurden`() {
        val ablage = Ablage(ordner)
        val kontakt = GespeicherterKontakt("a".repeat(32), "FP", byteArrayOf(1, 2, 3))
        ablage.kontakte("handy", "k").speichern(listOf(kontakt))
        val gelesen = ablage.kontakte("handy", "k").laden().single()
        assertEquals(listOf(kontakt.kontoId, kontakt.fingerabdruck), listOf(gelesen.kontoId, gelesen.fingerabdruck))
        assertEquals(kontakt.buendel.toList(), gelesen.buendel.toList())
        ablage.logstandSpeichern("handy", "k", Logstand(3, "ab"))
        assertEquals(Logstand(3, "ab"), ablage.logstand("handy", "k"))
    }

    @Test
    fun `eigene Operationen werden je Freigabe gemerkt`() {
        val ablage = Ablage(ordner)
        assertNull(ablage.eigeneOperationen("handy", "k").laden("f1"))
        ablage.eigeneOperationen("handy", "k").speichern("f1", EigeneOperation(1, "op1"))
        ablage.eigeneOperationen("handy", "k").speichern("f2", EigeneOperation(4, "op4"))
        ablage.eigeneOperationen("handy", "k").speichern("f1", EigeneOperation(2, "op2"))
        val gelesen = ablage.eigeneOperationen("handy", "k")
        assertEquals(EigeneOperation(2, "op2"), gelesen.laden("f1"))
        assertEquals(EigeneOperation(4, "op4"), gelesen.laden("f2"))
        assertNull(ablage.eigeneOperationen("pc", "k").laden("f1"))
    }

    // KRITISCH (E-B3e-6): Beides steht in einer Datei; das eine löscht das andere nicht.
    @Test
    fun `gesehene Nummer und eigene Operation bleiben beide gemerkt`() {
        val ablage = Ablage(ordner)
        assertEquals(0L, ablage.eigeneOperationen("handy", "k").gesehen("f1"))
        ablage.eigeneOperationen("handy", "k").gesehenSpeichern("f1", 7)
        ablage.eigeneOperationen("handy", "k").speichern("f1", EigeneOperation(2, "op2"))
        ablage.eigeneOperationen("handy", "k").gesehenSpeichern("f2", 3)
        val gelesen = ablage.eigeneOperationen("handy", "k")
        assertEquals(7L, gelesen.gesehen("f1"))
        assertEquals(EigeneOperation(2, "op2"), gelesen.laden("f1"))
    }

    // Wechselt ein Gerätename das Konto, gelten Kontakte und Log-Stand des alten nicht.
    @Test
    fun `Kontakte, Log-Stand und eigene Operationen eines anderen Kontos werden abgelehnt`() {
        val ablage = Ablage(ordner)
        ablage.kontakte("handy", "k").speichern(emptyList())
        ablage.logstandSpeichern("handy", "k", Logstand(1, "ab"))
        ablage.eigeneOperationen("handy", "k").speichern("f1", EigeneOperation(1, "op1"))
        assertThrows(Bedienfehler::class.java) { val _ = ablage.kontakte("handy", "anderes").laden() }
        assertThrows(Bedienfehler::class.java) { val _ = ablage.logstand("handy", "anderes") }
        assertThrows(Bedienfehler::class.java) { val _ = ablage.eigeneOperationen("handy", "anderes").laden("f1") }
    }

    // KRITISCH (B1): Nach „Konto löschen“ bleibt vom Gerät nichts liegen, auch nicht der
    // private Geräteschlüssel; andere Geräte bleiben unberührt.
    @Test
    fun `vergessen löscht alle Dateien des Geräts und nur sie`() {
        val ablage = Ablage(ordner)
        val namen = listOf(
            "geraet-%s.pem", "sitzung-%s.json", "schluessel-%s.json", "stand-%s.json",
            "kontakte-%s.json", "logstand-%s.json", "eigene-%s.json",
        )
        for (geraet in listOf("handy", "pc")) for (n in namen) File(ordner, n.format(geraet)).writeText("x")

        ablage.vergessen("handy")

        assertEquals(namen.map { it.format("pc") }.sorted(), ordner.list()!!.sorted())
    }

    companion object {
        private const val GEHEIM = "GEHEIMES-TOKEN-123"

        @JvmStatic
        fun faelle() = listOf(
            Fall("Sitzung", "sitzung-handy.json") { it.sitzung("handy") },
            Fall("Schlüssel", "schluessel-handy.json") { it.schluessel("handy", "k") },
            Fall("Sicherungsstand", "stand-handy.json") { it.sicherungsStand("handy", "k").laden() },
            Fall("Kontakte", "kontakte-handy.json") { it.kontakte("handy", "k").laden() },
            Fall("Log-Stand", "logstand-handy.json") { it.logstand("handy", "k") },
            Fall("eigene Operationen", "eigene-handy.json") { it.eigeneOperationen("handy", "k").laden("f1") },
        )
    }
}
