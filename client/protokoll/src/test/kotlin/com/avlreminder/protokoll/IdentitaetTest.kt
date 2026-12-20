package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.GeraeteLogArt
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/** B3d-1: Geräte-Log, X-Wing-Schlüssel und Bündel eines Kontos, wie App und Test-Client sie einrichten. */
class IdentitaetTest {

    private val bund = Schluesselbund(Personenschluessel.erzeugen(), SymmetrischerSchluessel.erzeugen())
    private val log = GeraetelogTest.FalscherServer()
    private val personen = KontakteTest.FalscherServer()
    private val xwingPlatz = XwingSchluesselTest.FalscherServer()

    /** Ein Gerät des Kontos mit eigenem abgelegtem Logstand; [xwing] = ob es X-Wing kann. */
    private inner class Geraet(val id: String, xwing: Boolean) {
        var stand: Logstand? = null
        val identitaet = Identitaet(
            KONTO_ANNA, id, bund, log, personen, xwingPlatz,
            if (xwing) ErsatzXwing.ErsatzPlattform() else null,
            object : LogstandAblage {
                override fun laden() = stand

                override fun speichern(stand: Logstand?) {
                    this@Geraet.stand = stand
                }
            },
        )

        fun einrichten() = runBlocking { identitaet.einrichten() }
    }

    /** Das Bündel des Kontos, wie es ein Kontakt vom Server bekommt und prüft. */
    private fun buendel() =
        Personenbuendel.pruefen(runBlocking { personen.buendelHolen(KONTO_ANNA) }!!, KONTO_ANNA, bund.person.oeffentlich.identitaet)

    class Fall(val name: String, val geraete: List<Boolean>, val mitXwing: Boolean) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("faelle")
    fun `X-Wing im Bündel nur, wenn alle Geräte es können`(fall: Fall) {
        // KRITISCH (B3-9): Sonst könnte ein älteres Gerät die Umschläge für die Person nicht öffnen.
        val geraete = fall.geraete.mapIndexed { i, x -> Geraet(ID[i], x) }
        val zuletzt = geraete.map { it.einrichten() }.last()
        assertEquals(fall.mitXwing, buendel().kannXwing)
        assertEquals(fall.mitXwing, zuletzt.buendel.kannXwing)
        assertEquals(fall.geraete, zuletzt.log.eintraege.map { it.kannXwing })
        // Ein Gerät ohne X-Wing erzeugt nie einen Schlüssel.
        if (fall.geraete.none { it }) assertNull(xwingPlatz.chiffrat)
    }

    @Test
    fun `alle X-Wing-Geräte eines Kontos haben denselben Schlüssel`() {
        val a = Geraet(ID[0], xwing = true).einrichten()
        val b = Geraet(ID[1], xwing = true).einrichten()
        assertArrayEquals(a.xwing!!.verfahren.oeffentlich, b.xwing!!.verfahren.oeffentlich)
        assertEquals(1, xwingPlatz.abgelegt)
        // Das zweite Gerät ändert am Bündel nichts.
        assertEquals(1, personen.veroeffentlicht)
    }

    @Test
    fun `kommt ein älteres Gerät dazu, wird das Bündel klassisch, der Schlüssel bleibt nutzbar`() {
        val neu = Geraet(ID[0], xwing = true)
        val vorher = neu.einrichten()
        assertTrue(vorher.buendel.kannXwing)
        Geraet(ID[1], xwing = false).einrichten()
        assertFalse(buendel().kannXwing)
        assertTrue(buendel().version > vorher.buendel.version)
        // Das X-Wing-Gerät öffnet Umschläge aus der Zeit davor weiter, veröffentlicht ihn aber nicht.
        val danach = neu.einrichten()
        assertFalse(danach.buendel.kannXwing)
        assertArrayEquals(vorher.xwing!!.verfahren.oeffentlich, danach.xwing!!.verfahren.oeffentlich)
    }

    @Test
    fun `wird das ältere Gerät gesperrt, kommt X-Wing ins Bündel zurück`() {
        val neu = Geraet(ID[0], xwing = true)
        neu.einrichten()
        Geraet(ID[1], xwing = false).einrichten()
        val danach = runBlocking { neu.identitaet.anderesGeraet(ID[1], GeraeteLogArt.GERAETE_LOG_ART_GESPERRT) }
        assertTrue(danach.buendel.kannXwing)
        assertTrue(buendel().kannXwing)
    }

    @Test
    fun `nach dem Update auf Android 17 trägt das Gerät X-Wing nach`() {
        Geraet(ID[0], xwing = false).einrichten()
        assertFalse(buendel().kannXwing)
        val danach = Geraet(ID[0], xwing = true).einrichten()
        assertEquals(listOf(false, true), danach.log.eintraege.map { it.kannXwing })
        assertTrue(buendel().kannXwing)
    }

    @Test
    fun `erneutes Einrichten schreibt nichts`() {
        val g = Geraet(ID[0], xwing = true)
        g.einrichten()
        g.einrichten()
        assertEquals(1, log.eintraege.size)
        assertEquals(1, personen.veroeffentlicht)
        assertEquals(1, xwingPlatz.abgelegt)
    }

    @Test
    fun `ein freigeschaltetes fremdes Gerät gilt bis zu seinem Eintrag als klassisch`() {
        val a = Geraet(ID[0], xwing = true)
        a.einrichten()
        val frei = GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET
        val danach = runBlocking { a.identitaet.anderesGeraet(ID[1], frei) }
        assertFalse(danach.log.geraete()[ID[1]]!!.kannXwing)
        assertFalse(buendel().kannXwing)
        // Hat es sich schon selbst mit X-Wing eingetragen, bleibt das beim erneuten Freischalten.
        Geraet(ID[1], xwing = true).einrichten()
        val wieder = runBlocking { a.identitaet.anderesGeraet(ID[1], frei) }
        assertTrue(wieder.log.geraete()[ID[1]]!!.kannXwing)
        assertTrue(buendel().kannXwing)
    }

    @Test
    fun `das eigene Gerät geht nicht über anderesGeraet`() {
        val a = Geraet(ID[0], xwing = true)
        assertThrows<IllegalArgumentException> {
            runBlocking { a.identitaet.anderesGeraet(ID[0], GeraeteLogArt.GERAETE_LOG_ART_GESPERRT) }
        }
        assertTrue(log.eintraege.isEmpty())
    }

    @Test
    fun `dieses Gerät sperren trägt die Sperre ein`() {
        val a = Geraet(ID[0], xwing = true)
        a.einrichten()
        runBlocking { a.identitaet.diesesGeraetSperren() }
        val geholt = runBlocking { Geraetelog.holen(log, KONTO_ANNA, bund.person.oeffentlich, a.stand) }
        assertEquals(GeraeteLogArt.GERAETE_LOG_ART_GESPERRT, geholt.geraete()[ID[0]]!!.art)
        assertEquals(2L, a.stand!!.nummer)
    }

    @Test
    fun `ein nicht freigeschaltetes Gerät sperrt sich ohne Eintrag`() {
        val a = Geraet(ID[0], xwing = false)
        log.vorDemAnhaengen = { throw GeraetNichtFreigeschaltet() }
        runBlocking { a.identitaet.diesesGeraetSperren() }
        assertTrue(log.eintraege.isEmpty())
        assertNull(a.stand)
    }

    @Test
    fun `Abweichungen zwischen Server und Log werden gemeldet`() {
        val a = Geraet(ID[0], xwing = true)
        a.einrichten()
        val gleich = runBlocking { a.identitaet.abweichungen(setOf(ID[0])) }
        assertTrue(gleich.keine)
        val anders = runBlocking { a.identitaet.abweichungen(setOf(ID[0], ID[2])) }
        assertEquals(setOf(ID[2]), anders.nurServer)
    }

    @Test
    fun `der Server darf Einträge nicht verschweigen`() {
        // KRITISCH (E-B3-2): Sonst könnte er eine Sperre ungeschehen machen.
        val a = Geraet(ID[0], xwing = true)
        a.einrichten()
        runBlocking { a.identitaet.anderesGeraet(ID[1], GeraeteLogArt.GERAETE_LOG_ART_GESPERRT) }
        assertNotNull(a.stand)
        log.eintraege.removeAt(log.eintraege.lastIndex)
        assertThrows<LogRueckschritt> { a.einrichten() }
        assertThrows<LogRueckschritt> { runBlocking { a.identitaet.abweichungen(setOf(ID[0])) } }
    }

    companion object {
        private val ID = listOf(
            "11111111111111111111111111111111",
            "22222222222222222222222222222222",
            "33333333333333333333333333333333",
        )

        @JvmStatic
        fun faelle() = listOf(
            Fall("ein Gerät mit X-Wing", listOf(true), mitXwing = true),
            Fall("ein Gerät ohne X-Wing", listOf(false), mitXwing = false),
            Fall("zwei Geräte mit X-Wing", listOf(true, true), mitXwing = true),
            Fall("X-Wing, dann ein älteres Gerät", listOf(true, false), mitXwing = false),
            Fall("älteres Gerät, dann X-Wing", listOf(false, true), mitXwing = false),
        )
    }
}
