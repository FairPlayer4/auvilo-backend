package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.GeraeteLogArt
import com.avlreminder.schnittstelle.v1.GeraeteLogEintrag
import com.avlreminder.schnittstelle.v1.GeraeteLogInhalt
import com.google.protobuf.ByteString
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.security.MessageDigest

class GeraetelogTest {

    /** Server im Speicher mit seinen Regeln: nur die nächste Nummer, höchstens 100 je Abruf. */
    class FalscherServer : GeraeteLogServer {
        val eintraege = mutableListOf<GeraeteLogEintrag>()
        var abrufe = 0

        /** Läuft vor dem Anhängen, z. B. ein anderes Gerät, das schneller ist. */
        var vorDemAnhaengen: (() -> Unit)? = null

        override suspend fun anhaengen(eintrag: GeraeteLogEintrag) {
            vorDemAnhaengen?.invoke()
            val nummer = GeraeteLogInhalt.parseFrom(eintrag.inhalt).nummer
            if (nummer != eintraege.size + 1L) throw LogNummerVergeben()
            eintraege += eintrag
        }

        override suspend fun holen(ab: Long): List<GeraeteLogEintrag> {
            abrufe++
            return eintraege.drop((ab - 1).toInt()).take(100)
        }
    }

    private val anna = Personenschluessel.erzeugen()

    private fun eintragen(
        server: FalscherServer,
        geraet: String,
        art: GeraeteLogArt = FREI,
        xwing: Boolean = false,
        bekannt: Logstand? = null,
    ) = runBlocking { Geraetelog.eintragen(server, KONTO_ANNA, anna, geraet, art, xwing, bekannt) }

    @Test
    fun `eingetragene Geräte stehen im geholten Log`() {
        val server = FalscherServer()
        eintragen(server, G1)
        eintragen(server, G2, xwing = true)
        eintragen(server, G1, GESPERRT)
        val log = runBlocking { Geraetelog.holen(server, KONTO_ANNA, anna.oeffentlich, null) }
        assertEquals(listOf(1L, 2L, 3L), log.eintraege.map { it.nummer })
        assertEquals(setOf(G2), log.freigeschaltet())
        assertEquals(3, log.stand!!.nummer)
    }

    @Test
    fun `leeres Log hat keinen Stand und keine Geräte`() {
        val log = runBlocking { Geraetelog.holen(FalscherServer(), KONTO_ANNA, anna.oeffentlich, null) }
        assertNull(log.stand)
        assertTrue(log.freigeschaltet().isEmpty())
        assertFalse(log.alleKoennenXwing())
    }

    @Test
    fun `trägt nicht erneut ein, was schon gilt`() {
        val server = FalscherServer()
        eintragen(server, G1)
        eintragen(server, G1)
        assertEquals(1, server.eintraege.size)
        // Gegenprobe: Ändert sich etwas, kommt ein Eintrag dazu.
        eintragen(server, G1, xwing = true)
        assertEquals(2, server.eintraege.size)
    }

    @Test
    fun `schreibt ein anderes Gerät dazwischen, hängt es danach an`() {
        val server = FalscherServer()
        eintragen(server, G1)
        server.vorDemAnhaengen = {
            server.vorDemAnhaengen = null
            runBlocking { Geraetelog.eintragen(server, KONTO_ANNA, anna, G3, FREI, false, null) }
        }
        val log = eintragen(server, G2)
        assertEquals(listOf(G1, G3, G2), log.eintraege.map { it.geraetId })
        assertDoesNotThrow { runBlocking { Geraetelog.holen(server, KONTO_ANNA, anna.oeffentlich, log.stand) } }
    }

    @Test
    fun `gibt nach drei vergebenen Nummern auf`() {
        val server = FalscherServer()
        server.vorDemAnhaengen = { throw LogNummerVergeben() }
        assertThrows<LogNummerVergeben> { eintragen(server, G1) }
    }

    @Test
    fun `holt mehr als 100 Einträge in mehreren Abrufen`() {
        val server = FalscherServer()
        repeat(150) { eintragen(server, if (it % 2 == 0) G1 else G2, if (it % 4 < 2) FREI else GESPERRT) }
        server.abrufe = 0
        val log = runBlocking { Geraetelog.holen(server, KONTO_ANNA, anna.oeffentlich, null) }
        assertEquals(150, log.eintraege.size)
        assertEquals(3, server.abrufe)
    }

    // --- Auswertung --------------------------------------------------------

    @Test
    fun `X-Wing nur, wenn alle freigeschalteten Geräte es können`() {
        val server = FalscherServer()
        eintragen(server, G1, xwing = true)
        assertTrue(eintragen(server, G2, xwing = true).alleKoennenXwing())
        assertFalse(eintragen(server, G3, xwing = false).alleKoennenXwing())
        // Ein gesperrtes Gerät zählt nicht mehr mit.
        assertTrue(eintragen(server, G3, GESPERRT).alleKoennenXwing())
    }

    @Test
    fun `meldet Geräte, die nur der Server oder nur das Log als freigeschaltet führt`() {
        val server = FalscherServer()
        eintragen(server, G1)
        val log = eintragen(server, G2)
        assertTrue(log.abweichungen(setOf(G1, G2)).keine)
        assertEquals(Abweichung(nurServer = setOf(G3), nurLog = setOf(G2)), log.abweichungen(setOf(G1, G3)))
    }

    // --- Prüfen ------------------------------------------------------------

    data class Fall(val name: String, val verfaelschen: (eintraege: List<GeraeteLogEintrag>, anna: Personenschluessel) -> List<GeraeteLogEintrag>) {
        override fun toString() = name
    }

    // KRITISCH (E-B3-2): Der Server hängt nur an. Er darf keine Einträge
    // erfinden, weglassen, umstellen oder verändern; jedes Gerät merkt das.
    @ParameterizedTest(name = "{0}")
    @MethodSource("verfaelschteLogs")
    fun `lehnt verfälschtes Log ab`(fall: Fall) {
        val server = FalscherServer()
        eintragen(server, G1)
        eintragen(server, G2)
        eintragen(server, G1, GESPERRT)
        val falsch = fall.verfaelschen(server.eintraege.toList(), anna)
        assertThrows<LogUngueltig> { Geraetelog.pruefen(falsch, KONTO_ANNA, anna.oeffentlich, null) }
        // Gegenprobe: unverfälscht geht es durch.
        assertDoesNotThrow { Geraetelog.pruefen(server.eintraege, KONTO_ANNA, anna.oeffentlich, null) }
    }

    @Test
    fun `lehnt Log eines anderen Kontos ab`() {
        val server = FalscherServer()
        eintragen(server, G1)
        assertThrows<LogUngueltig> { Geraetelog.pruefen(server.eintraege, KONTO_BEN, anna.oeffentlich, null) }
    }

    @Test
    fun `nimmt ein Log an, das den bekannten Stand fortsetzt`() {
        val server = FalscherServer()
        eintragen(server, G1)
        val bekannt = eintragen(server, G2).stand
        eintragen(server, G1, GESPERRT)
        val log = Geraetelog.pruefen(server.eintraege, KONTO_ANNA, anna.oeffentlich, bekannt)
        assertEquals(3, log.eintraege.size)
        assertDoesNotThrow { Geraetelog.pruefen(server.eintraege.take(2), KONTO_ANNA, anna.oeffentlich, bekannt) }
    }

    // KRITISCH (E-B3-2): Sonst könnte der Server eine Sperre ungeschehen machen,
    // indem er das Log vor ihr enden lässt oder eine andere Vorgeschichte zeigt.
    @Test
    fun `lehnt ab, wenn der Server Einträge verschweigt`() {
        val server = FalscherServer()
        eintragen(server, G1)
        eintragen(server, G2)
        val bekannt = eintragen(server, G1, GESPERRT).stand
        assertThrows<LogRueckschritt> { Geraetelog.pruefen(server.eintraege.take(2), KONTO_ANNA, anna.oeffentlich, bekannt) }
    }

    @Test
    fun `lehnt ab, wenn der Server eine andere Vorgeschichte zeigt`() {
        val server = FalscherServer()
        eintragen(server, G1)
        val bekannt = eintragen(server, G1, GESPERRT).stand
        // Ein echt signiertes, aber anderes Log gleicher Länge (z. B. aus einer
        // Zeit, in der ein anderes Gerät schneller war).
        val anderes = FalscherServer()
        eintragen(anderes, G1)
        eintragen(anderes, G2)
        assertThrows<LogRueckschritt> { Geraetelog.pruefen(anderes.eintraege, KONTO_ANNA, anna.oeffentlich, bekannt) }
    }

    companion object {
        private const val G1 = "11111111111111111111111111111111"
        private const val G2 = "22222222222222222222222222222222"
        private const val G3 = "33333333333333333333333333333333"
        private val FREI = GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET
        private val GESPERRT = GeraeteLogArt.GERAETE_LOG_ART_GESPERRT

        private fun neuSigniert(e: GeraeteLogEintrag, signierer: Personenschluessel, zweck: Signaturzweck = Signaturzweck.GERAETELOG, aendern: GeraeteLogInhalt.Builder.() -> Unit = {}): GeraeteLogEintrag {
            val inhalt = GeraeteLogInhalt.parseFrom(e.inhalt).toBuilder().apply(aendern).build().toByteArray()
            return GeraeteLogEintrag.newBuilder()
                .setInhalt(ByteString.copyFrom(inhalt))
                .setSignatur(ByteString.copyFrom(signierer.signieren(zweck, inhalt)))
                .build()
        }

        private fun List<GeraeteLogEintrag>.ersetze(i: Int, neu: GeraeteLogEintrag) = toMutableList().also { it[i] = neu }

        private fun sha(e: GeraeteLogEintrag) = ByteString.copyFrom(MessageDigest.getInstance("SHA-256").digest(e.inhalt.toByteArray()))

        @JvmStatic
        fun verfaelschteLogs() = listOf(
            Fall("lehnt Lücke ab") { l, _ -> listOf(l[0], l[2]) },
            Fall("lehnt Log ohne den ersten Eintrag ab") { l, _ -> l.drop(1) },
            Fall("lehnt vertauschte Einträge ab") { l, _ -> listOf(l[0], l[2], l[1]) },
            Fall("lehnt doppelten Eintrag ab") { l, _ -> l + l[2] },
            Fall("lehnt Eintrag ab, den eine andere Person signiert hat") { l, _ ->
                l.ersetze(1, neuSigniert(l[1], Personenschluessel.erzeugen()))
            },
            Fall("lehnt Eintrag mit Signatur für einen anderen Zweck ab") { l, a ->
                l.ersetze(2, neuSigniert(l[2], a, Signaturzweck.PERSONENBUENDEL))
            },
            Fall("lehnt veränderten Inhalt ab") { l, _ ->
                val inhalt = l[2].inhalt.toByteArray()
                l.ersetze(2, l[2].toBuilder().setInhalt(ByteString.copyFrom(inhalt.kippe(inhalt.size - 1))).build())
            },
            Fall("lehnt veränderte Signatur ab") { l, _ ->
                val sig = l[1].signatur.toByteArray()
                l.ersetze(1, l[1].toBuilder().setSignatur(ByteString.copyFrom(sig.kippe(sig.size - 1))).build())
            },
            Fall("lehnt Eintrag eines anderen Kontos ab, auch richtig signiert") { l, a ->
                l.ersetze(1, neuSigniert(l[1], a) { kontoId = KONTO_BEN })
            },
            Fall("lehnt falschen Vorgänger ab, auch richtig signiert") { l, a ->
                l.ersetze(2, neuSigniert(l[2], a) { vorgaenger = sha(l[0]) })
            },
            Fall("lehnt falsche Nummer ab, auch richtig signiert und verkettet") { l, a ->
                l.ersetze(2, neuSigniert(l[2], a) { nummer = 7 })
            },
            Fall("lehnt ersten Eintrag mit Vorgänger ab") { l, a ->
                l.ersetze(0, neuSigniert(l[0], a) { vorgaenger = sha(l[2]) })
            },
            Fall("lehnt ungültige Geräte-ID ab") { l, a ->
                l.ersetze(2, neuSigniert(l[2], a) { geraetId = "G1" })
            },
            Fall("lehnt Art ohne Angabe ab") { l, a ->
                l.ersetze(2, neuSigniert(l[2], a) { art = GeraeteLogArt.GERAETE_LOG_ART_UNSPECIFIED })
            },
            Fall("lehnt ausgetauschten Eintrag ab, der neu signiert ist") { l, a ->
                // Gesperrt → freigeschaltet: Nummer und Vorgänger stimmen, der
                // folgende Eintrag fehlt aber hier, also prüft das Ende.
                l.ersetze(1, neuSigniert(l[1], a) { geraetId = G3 }) + neuSigniert(l[2], a) { nummer = 4 }
            },
        )
    }
}
