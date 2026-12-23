package com.avlreminder.protokoll

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/** Weg A (docs/b3-entwurf.md): der X-Wing-Schlüssel, mit dem Tresor verschlüsselt auf dem Server. */
class XwingSchluesselTest {

    /** Der Platz auf dem Server mit seiner Regel: nur einmal beschreibbar. */
    class FalscherServer : XwingSchluesselServer {
        var chiffrat: ByteArray? = null
        var abgelegt = 0

        /** Läuft vor dem Ablegen, z. B. ein anderes Gerät, das schneller ist. */
        var vorDemAblegen: (() -> Unit)? = null

        override suspend fun holen() = chiffrat?.copyOf()

        override suspend fun ablegen(chiffrat: ByteArray) {
            vorDemAblegen?.invoke()
            if (this.chiffrat != null) throw XwingSchluesselVorhanden()
            abgelegt++
            this.chiffrat = chiffrat.copyOf()
        }
    }

    private val tresor = SymmetrischerSchluessel.erzeugen()
    private val server = FalscherServer()
    private val plattform = ErsatzXwing.ErsatzPlattform()

    private suspend fun besorgen(t: SymmetrischerSchluessel = tresor, konto: String = KONTO) =
        XwingSchluessel.besorgen(t, konto, server, plattform)

    /** Ob [a] Umschläge öffnet, die für den öffentlichen Schlüssel von [b] verpackt sind. */
    private fun gleicherSchluessel(a: XwingVerfahren, b: XwingVerfahren): Boolean {
        val info = "test".toByteArray()
        val klartext = "freigabe-schlüssel".toByteArray()
        return a.oeffentlich.contentEquals(b.oeffentlich) &&
            a.entpacken(b.verpacken(b.oeffentlich, klartext, info), info).contentEquals(klartext)
    }

    @Test
    fun `erstes Gerät erzeugt den Schlüssel und legt ihn ab`() = runBlocking {
        val k = besorgen()
        assertEquals(1, plattform.erzeugt)
        assertEquals(1, server.abgelegt)
        assertArrayEquals(k.privat, XwingSchluessel.entschluesseln(server.chiffrat!!, tresor, KONTO))
    }

    // KRITISCH: Ein weiteres eigenes Gerät (auch nach einer Wiederherstellung:
    // gleicher Tresor aus dem Backup) bekommt denselben Schlüssel, ohne einen
    // neuen zu erzeugen.
    @Test
    fun `weiteres Gerät übernimmt den vorhandenen Schlüssel`() = runBlocking {
        val erstes = besorgen()
        val zweites = besorgen(SymmetrischerSchluessel.ausGeheimenBytes(tresor.geheimeBytes()))
        assertEquals(1, plattform.erzeugt)
        assertEquals(1, server.abgelegt)
        assertArrayEquals(erstes.privat, zweites.privat)
        assertEquals(true, gleicherSchluessel(zweites.verfahren, erstes.verfahren))
    }

    @Test
    fun `holen nimmt den vorhandenen Schlüssel und erzeugt nie einen`() = runBlocking {
        assertNull(XwingSchluessel.holen(tresor, KONTO, server, plattform))
        assertEquals(0, plattform.erzeugt)
        assertNull(server.chiffrat)
        val erstes = besorgen()
        val geholt = XwingSchluessel.holen(tresor, KONTO, server, plattform)!!
        assertArrayEquals(erstes.privat, geholt.privat)
        assertEquals(1, plattform.erzeugt)
    }

    // KRITISCH: Zwei Geräte schalten gleichzeitig ein. Wer zu spät ablegt, nimmt
    // den Schlüssel des schnelleren, nicht seinen eigenen.
    @Test
    fun `wer zu spät ablegt, übernimmt den Schlüssel des schnelleren Geräts`() = runBlocking {
        val schneller = ErsatzXwing.ErsatzPlattform().erzeugen()
        server.vorDemAblegen = {
            server.vorDemAblegen = null
            server.chiffrat = XwingSchluessel.verschluesseln(schneller, tresor, KONTO)
        }
        val k = besorgen()
        assertEquals(1, plattform.erzeugt, "einen eigenen erzeugt, aber verworfen")
        assertEquals(0, server.abgelegt)
        assertArrayEquals(schneller, k.privat)
        assertEquals(true, gleicherSchluessel(k.verfahren, plattform.laden(schneller)))
    }

    @Test
    fun `gibt auf, wenn der Platz immer belegt gemeldet wird und leer bleibt`() = runBlocking {
        server.vorDemAblegen = { throw XwingSchluesselVorhanden() }
        assertThrows<XwingSchluesselVorhanden> { besorgen() }
        assertNull(server.chiffrat)
    }

    class Unlesbar(val name: String, val vorbereiten: (FalscherServer, SymmetrischerSchluessel) -> Unit) {
        override fun toString() = name
    }

    // KRITISCH: Lässt sich der abgelegte Schlüssel nicht öffnen, ist das ein
    // Fehler; das Gerät ersetzt ihn nie durch einen eigenen.
    @ParameterizedTest(name = "{0}")
    @MethodSource("unlesbar")
    fun `lehnt unlesbaren Schlüssel ab und ersetzt ihn nicht`(fall: Unlesbar) = runBlocking {
        fall.vorbereiten(server, tresor)
        val vorher = server.chiffrat!!.copyOf()
        assertThrows<EntschluesselnFehlgeschlagen> { besorgen() }
        assertThrows<EntschluesselnFehlgeschlagen> { XwingSchluessel.holen(tresor, KONTO, server, plattform) }
        assertArrayEquals(vorher, server.chiffrat)
        assertEquals(0, plattform.erzeugt)
    }

    companion object {
        private const val KONTO = "0123456789abcdef0123456789abcdef"
        private const val ANDERES_KONTO = "fedcba9876543210fedcba9876543210"

        private fun gueltig() = ErsatzXwing.ErsatzPlattform().erzeugen()

        @JvmStatic
        fun unlesbar() = listOf(
            Unlesbar("anderer Tresorschlüssel (Neuanfang)") { s, _ ->
                s.chiffrat = XwingSchluessel.verschluesseln(gueltig(), SymmetrischerSchluessel.erzeugen(), KONTO)
            },
            Unlesbar("für ein anderes Konto verschlüsselt") { s, t ->
                s.chiffrat = XwingSchluessel.verschluesseln(gueltig(), t, ANDERES_KONTO)
            },
            Unlesbar("mit dem Tresor, aber für die Datensicherung") { s, t ->
                s.chiffrat = t.verschluesseln(gueltig(), (Zweck.DATENSICHERUNG + KONTO).toByteArray())
            },
            Unlesbar("verändertes Byte") { s, t ->
                s.chiffrat = XwingSchluessel.verschluesseln(gueltig(), t, KONTO).also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
            },
            Unlesbar("entschlüsselt, aber kein Keyset") { s, t ->
                s.chiffrat = XwingSchluessel.verschluesseln("kein keyset".toByteArray(), t, KONTO)
            },
        )
    }
}
