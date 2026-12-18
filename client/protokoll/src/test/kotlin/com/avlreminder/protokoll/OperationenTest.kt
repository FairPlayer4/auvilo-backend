package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.protokoll.inhalt.v1.SignierteOperation
import com.google.protobuf.ByteString
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.security.MessageDigest

class OperationenTest {
    private val anna = Testperson(KONTO_ANNA, mitXwing = false)
    private val ben = Testperson(KONTO_BEN, mitXwing = false)
    private val alle = listOf(anna, ben).associateBy { it.konto }
    private val schluessel = SymmetrischerSchluessel.erzeugen()

    private fun inhalt(absender: String = KONTO_ANNA, freigabe: String = FREIGABE, version: Int = 1): OperationInhalt.Builder =
        OperationInhalt.newBuilder()
            .setOperationId("0".repeat(31) + "1")
            .setFreigabeId(freigabe)
            .setSchluesselVersion(version)
            .setAbsender(absender)
            .setNummer(1)
            .addAenderungen(Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad("titel").setWert(ByteString.copyFromUtf8("x"))))

    /** Wie der Server sie liefert: mit seiner Nummer, ID und dem Konto der Sitzung. */
    private fun vomServer(chiffrat: ByteArray, id: String = "0".repeat(31) + "1", absender: String = KONTO_ANNA) =
        ServerOperation(7, id, absender, chiffrat)

    private fun oeffnen(op: ServerOperation, freigabe: String = FREIGABE, version: Int = 1, mit: SymmetrischerSchluessel = schluessel) =
        Operationen.oeffnen(op, freigabe, version, mit) { alle[it]?.buendel }

    @Test
    fun `Ben öffnet Annas Operation`() {
        val gesendet = inhalt().build()
        val gelesen = oeffnen(vomServer(Operationen.versiegeln(gesendet, anna.schluessel, schluessel)))
        assertEquals(gesendet, gelesen.inhalt)
        assertEquals(7, gelesen.nummer)
        // Der Hash geht über die signierten Bytes; der Nachfolger nennt ihn als Vorgänger.
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(gesendet.toByteArray()), gelesen.hash)
    }

    @Test
    fun `versiegeln lehnt zu große Operation ab`() {
        val gross = inhalt().addAenderungen(Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setWert(ByteString.copyFrom(ByteArray(Operationen.MAX_CHIFFRAT))))).build()
        assertThrows<IllegalArgumentException> { Operationen.versiegeln(gross, anna.schluessel, schluessel) }
    }

    class Fall(private val name: String, val versuch: OperationenTest.() -> Unit) {
        override fun toString() = name
    }

    // KRITISCH (E-B3-6): Eine Operation gilt nur, wenn Freigabe, Version, ID und
    // Absender mit dem Server übereinstimmen und der Absender selbst signiert hat.
    @ParameterizedTest
    @MethodSource("ablehnungen")
    fun `lehnt Operation ab`(fall: Fall) {
        assertThrows<OperationUngueltig> { fall.versuch(this) }
    }

    companion object {
        @JvmStatic
        fun ablehnungen() = listOf(
            Fall("mit anderem Schlüssel verschlüsselt") {
                oeffnen(vomServer(Operationen.versiegeln(inhalt().build(), anna.schluessel, SymmetrischerSchluessel.erzeugen())))
            },
            // Der Server legt eine Operation aus Freigabe X in Freigabe Y ab (gleicher
            // Schlüssel angenommen): die Associated Data passt nicht.
            Fall("aus einer anderen Freigabe") {
                oeffnen(vomServer(Operationen.versiegeln(inhalt(freigabe = "a".repeat(32)).build(), anna.schluessel, schluessel)))
            },
            Fall("mit anderer Version") {
                oeffnen(vomServer(Operationen.versiegeln(inhalt(version = 2).build(), anna.schluessel, schluessel)))
            },
            // Associated Data passt, aber im signierten Inhalt steht eine andere Freigabe.
            Fall("Inhalt nennt eine andere Freigabe") {
                val i = inhalt(freigabe = "a".repeat(32)).build()
                val s = SignierteOperation.newBuilder().setInhalt(i.toByteString())
                    .setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.OPERATION, i.toByteArray()))).build()
                oeffnen(vomServer(schluessel.verschluesseln(s.toByteArray(), Operationen.zugehoerig(FREIGABE, 1))))
            },
            // Signierter Inhalt passt, aber die Associated Data nennt eine andere
            // Freigabe: Das Chiffrat gehört nicht hierher.
            Fall("Chiffrat an eine andere Freigabe gebunden") {
                val i = inhalt().build()
                val s = SignierteOperation.newBuilder().setInhalt(i.toByteString())
                    .setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.OPERATION, i.toByteArray()))).build()
                oeffnen(vomServer(schluessel.verschluesseln(s.toByteArray(), Operationen.zugehoerig("a".repeat(32), 1))))
            },
            // Associated Data passt, aber im signierten Inhalt steht eine andere Version.
            Fall("Inhalt nennt eine andere Version") {
                val i = inhalt(version = 2).build()
                val s = SignierteOperation.newBuilder().setInhalt(i.toByteString())
                    .setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.OPERATION, i.toByteArray()))).build()
                oeffnen(vomServer(schluessel.verschluesseln(s.toByteArray(), Operationen.zugehoerig(FREIGABE, 1))))
            },
            Fall("andere ID als beim Server") {
                oeffnen(vomServer(Operationen.versiegeln(inhalt().build(), anna.schluessel, schluessel), id = "f".repeat(32)))
            },
            // Ben lässt Annas Operation unter seinem Konto anhängen.
            Fall("anderer Absender als beim Server") {
                oeffnen(vomServer(Operationen.versiegeln(inhalt().build(), anna.schluessel, schluessel), absender = KONTO_BEN))
            },
            // Ben schreibt im Namen von Anna, der Server glaubt ihm (oder ist manipuliert).
            Fall("im Namen von Anna, von Ben signiert") {
                oeffnen(vomServer(Operationen.versiegeln(inhalt().build(), ben.schluessel, schluessel)))
            },
            Fall("mit Signatur für einen anderen Zweck") {
                val i = inhalt().build()
                val s = SignierteOperation.newBuilder().setInhalt(i.toByteString())
                    .setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.UMSCHLAGINHALT, i.toByteArray()))).build()
                oeffnen(vomServer(schluessel.verschluesseln(s.toByteArray(), Operationen.zugehoerig(FREIGABE, 1))))
            },
            Fall("Absender unbekannt") {
                Operationen.oeffnen(vomServer(Operationen.versiegeln(inhalt().build(), anna.schluessel, schluessel)), FREIGABE, 1, schluessel) { null }
            },
            Fall("Chiffrat verändert") {
                val c = Operationen.versiegeln(inhalt().build(), anna.schluessel, schluessel)
                oeffnen(vomServer(c.kippe(c.size / 2)))
            },
            Fall("keine Operation im Chiffrat") {
                oeffnen(vomServer(schluessel.verschluesseln(byteArrayOf(0x0a, 0x7f), Operationen.zugehoerig(FREIGABE, 1))))
            },
        )
    }
}
