package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.schnittstelle.v1.Umschlag
import com.avlreminder.schnittstelle.v1.UmschlagInhalt
import com.google.protobuf.ByteString
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource

class UmschlaegeTest {
    private val anna = Testperson(KONTO_ANNA, mitXwing = true)
    private val ben = Testperson(KONTO_BEN, mitXwing = true)
    private val carl = Testperson(KONTO_CARL, mitXwing = false)
    private val alle = listOf(anna, ben, carl).associateBy { it.konto }
    private val schluessel = SymmetrischerSchluessel.erzeugen()
    private val probe = "Punkt 3 abgehakt".toByteArray()

    /** Anna verpackt [schluessel] für [an]. */
    private fun vonAnna(an: Testperson = ben, stufe: Stufe = Stufe.STUFE_XWING, freigabe: String = FREIGABE, version: Int = 1) =
        Umschlaege.verpacken(schluessel, freigabe, version, an.buendel, stufe, anna.schluessel, KONTO_ANNA, anna.xwing)

    private fun entpacken(u: Umschlag, als: Testperson = ben, freigabe: String = FREIGABE, buendel: (String) -> Personenbuendel? = { alle[it]?.buendel }) =
        Umschlaege.entpacken(u, freigabe, als.konto, als.schluessel, buendel, als.xwing)

    /** Prüft, dass [e] wirklich [schluessel] enthält: Chiffrat von dem einen, mit dem anderen geöffnet. */
    private fun derselbeSchluessel(e: EntpackterUmschlag) =
        assertArrayEquals(probe, e.schluessel.entschluesseln(schluessel.verschluesseln(probe, byteArrayOf()), byteArrayOf()))

    @ParameterizedTest
    @EnumSource(value = Stufe::class, names = ["STUFE_KLASSISCH", "STUFE_XWING"])
    fun `Ben entpackt Annas Umschlag in jeder Stufe`(stufe: Stufe) {
        val e = entpacken(vonAnna(stufe = stufe, version = 3))
        derselbeSchluessel(e)
        assertEquals(stufe, e.stufe)
        assertEquals(3, e.version)
        assertEquals(KONTO_ANNA, e.absender)
    }

    @Test
    fun `Carl ohne X-Wing entpackt einen klassischen Umschlag`() {
        derselbeSchluessel(entpacken(vonAnna(an = carl, stufe = Stufe.STUFE_KLASSISCH), als = carl))
    }

    @Test
    fun `X-Wing verpacken lehnt Empfänger ohne X-Wing-Schlüssel ab`() {
        assertThrows<IllegalArgumentException> { vonAnna(an = carl, stufe = Stufe.STUFE_XWING) }
    }

    @Test
    fun `X-Wing verpacken lehnt ein Gerät ohne X-Wing ab`() {
        assertThrows<IllegalArgumentException> {
            Umschlaege.verpacken(schluessel, FREIGABE, 1, ben.buendel, Stufe.STUFE_XWING, carl.schluessel, KONTO_CARL, null)
        }
    }

    // KRITISCH (E-B3e-7): Die App sagt dann „dieses Handy kann das nicht“ statt „die Daten passen
    // nicht zusammen“. Das darf nur ein echter Umschlag auslösen, kein gefälschter.
    @Test
    fun `ein echter X-Wing-Umschlag auf einem Gerät ohne X-Wing hat einen eigenen Fehler`() {
        fun ohneXwing(u: Umschlag) = Umschlaege.entpacken(u, FREIGABE, KONTO_BEN, ben.schluessel, { alle[it]?.buendel }, null)
        assertThrows<GeraetOhneXwing> { ohneXwing(vonAnna()) }
        val gefaelscht = assertThrows<UmschlagUngueltig> { ohneXwing(umgebaut(signierer = carl.schluessel) {}) }
        assertFalse(gefaelscht is GeraetOhneXwing)
        derselbeSchluessel(ohneXwing(vonAnna(stufe = Stufe.STUFE_KLASSISCH)))
    }

    /** Ein Ablehnungsfall: was Ben bekommt und wie er es liest. */
    class Fall(private val name: String, val grund: String? = null, val versuch: UmschlaegeTest.() -> Unit) {
        override fun toString() = name
    }

    // KRITISCH (E-B3-4, Review A4): Ben nimmt nur Umschläge an, die zu dieser
    // Freigabe, an ihn und vom genannten Absender signiert sind, und die sich mit
    // dem Schlüssel der genannten Stufe öffnen lassen.
    @ParameterizedTest
    @MethodSource("ablehnungen")
    fun `lehnt Umschlag ab`(fall: Fall) {
        val e = assertThrows<UmschlagUngueltig> { fall.versuch(this) }
        // Wo HPKE ohnehin scheitert, zählt der genannte Grund: die Prüfung davor.
        fall.grund?.let { assertTrue(e.message!!.contains(it), "Grund: ${e.message}") }
    }

    /** Annas Umschlag mit verändertem Inhalt, von [signierer] neu signiert. */
    private fun umgebaut(signierer: Personenschluessel = anna.schluessel, stufe: Stufe = Stufe.STUFE_XWING, aendern: UmschlagInhalt.Builder.() -> Unit): Umschlag {
        val inhalt = UmschlagInhalt.parseFrom(vonAnna(stufe = stufe).inhalt).toBuilder().apply(aendern).build().toByteArray()
        return Umschlag.newBuilder()
            .setInhalt(ByteString.copyFrom(inhalt))
            .setSignatur(ByteString.copyFrom(signierer.signieren(Signaturzweck.UMSCHLAGINHALT, inhalt)))
            .build()
    }

    companion object {
        @JvmStatic
        fun ablehnungen() = listOf(
            Fall("für eine andere Freigabe", grund = "anderen Freigabe") { entpacken(vonAnna(freigabe = "a".repeat(32))) },
            Fall("für ein anderes Konto", grund = "anderes Konto") { entpacken(vonAnna(an = ben), als = carl) },
            // Anna nimmt Bens Umschlag aus Freigabe 1 und gibt ihn als einen für
            // Freigabe 2 aus: Die Signatur stimmt, aber HPKE ist an die Info gebunden.
            Fall("umetikettiert auf eine andere Freigabe") {
                entpacken(umgebaut { freigabeId = "a".repeat(32) }, freigabe = "a".repeat(32))
            },
            Fall("umetikettiert auf eine andere Version") { entpacken(umgebaut { schluesselVersion = 2 }) },
            Fall("mit Version 0") { entpacken(vonAnna(version = 0)) },
            Fall("Signatur verändert") {
                val u = vonAnna()
                entpacken(u.toBuilder().setSignatur(ByteString.copyFrom(u.signatur.toByteArray().kippe(0))).build())
            },
            Fall("Inhalt verändert") {
                val u = vonAnna()
                entpacken(u.toBuilder().setInhalt(ByteString.copyFrom(u.inhalt.toByteArray().kippe(u.inhalt.size() - 1))).build())
            },
            Fall("von Carl signiert, Absender Anna") { entpacken(umgebaut(signierer = carl.schluessel) {}) },
            Fall("mit Bündelsignatur statt Umschlagsignatur") {
                val u = vonAnna()
                entpacken(u.toBuilder().setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.PERSONENBUENDEL, u.inhalt.toByteArray()))).build())
            },
            Fall("Absender unbekannt") { entpacken(vonAnna(), buendel = { if (it == KONTO_ANNA) null else alle[it]?.buendel }) },
            Fall("klassisch verpackt, als X-Wing ausgegeben") {
                entpacken(umgebaut(stufe = Stufe.STUFE_KLASSISCH) { stufe = Stufe.STUFE_XWING })
            },
            Fall("X-Wing verpackt, als klassisch ausgegeben") { entpacken(umgebaut { stufe = Stufe.STUFE_KLASSISCH }) },
            Fall("ohne Stufe") { entpacken(umgebaut { stufe = Stufe.STUFE_UNSPECIFIED }) },
            Fall("Chiffrat leer") { entpacken(umgebaut { chiffrat = ByteString.EMPTY }) },
            Fall("Inhalt kein UmschlagInhalt") {
                val inhalt = byteArrayOf(0x0a, 0x7f)
                entpacken(Umschlag.newBuilder().setInhalt(ByteString.copyFrom(inhalt)).setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.UMSCHLAGINHALT, inhalt))).build())
            },
            // Ein sonst gültiger Umschlag, von Anna mit einem unbekannten Feld
            // aufgebläht und neu signiert: Über 4 KiB nimmt ihn niemand an.
            Fall("Inhalt zu groß") {
                val u = vonAnna()
                val fuellung = ByteArray(4 shl 10)
                // Feld 99, Länge als Varint (4096 = 0x80 0x20).
                val inhalt = u.inhalt.toByteArray() + byteArrayOf(0x9a.toByte(), 0x06, 0x80.toByte(), 0x20) + fuellung
                entpacken(
                    Umschlag.newBuilder().setInhalt(ByteString.copyFrom(inhalt))
                        .setSignatur(ByteString.copyFrom(anna.schluessel.signieren(Signaturzweck.UMSCHLAGINHALT, inhalt))).build(),
                )
            },
        )
    }
}
