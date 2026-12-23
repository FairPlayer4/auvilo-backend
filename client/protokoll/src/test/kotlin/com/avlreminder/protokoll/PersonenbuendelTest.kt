package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Buendel
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.protobuf.ByteString
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class PersonenbuendelTest {

    data class Fall(val name: String, val bauen: (anna: Personenschluessel, mallory: Personenschluessel) -> Buendel) {
        override fun toString() = name
    }

    @Test
    fun `eigenes Bündel lässt sich mit Konto-ID und Fingerabdruck prüfen`() {
        val anna = Personenschluessel.erzeugen()
        val b = Personenbuendel.erzeugen(anna, KONTO_ANNA, 3)
        val geprueft = Personenbuendel.pruefen(b.signiert, KONTO_ANNA, anna.oeffentlich.identitaet)
        assertEquals(3, geprueft.version)
        assertEquals(KONTO_ANNA, geprueft.kontoId)
        assertFalse(geprueft.kannXwing)
        // Was im Bündel steht, verpackt wirklich für Anna.
        val schluessel = SymmetrischerSchluessel.erzeugen()
        val chiffrat = schluessel.verschluesseln(byteArrayOf(1, 2, 3), byteArrayOf())
        val info = Umschlaege.info(FREIGABE, 1, KONTO_ANNA)
        val ausgepackt = anna.entpacken(geprueft.schluessel.verpacken(schluessel, info), info)
        assertEquals(listOf<Byte>(1, 2, 3), ausgepackt.entschluesseln(chiffrat, byteArrayOf()).toList())
    }

    @Test
    fun `Bündel mit X-Wing-Schlüssel zählt als X-Wing-fähig`() {
        val anna = Personenschluessel.erzeugen()
        val b = TinkHilfe.buendel(TinkHilfe.inhalt(anna, KONTO_ANNA).setVerpackenXwing(ByteString.copyFrom(ByteArray(1216))), anna)
        assertTrue(Personenbuendel.pruefen(b, KONTO_ANNA, anna.oeffentlich.identitaet).kannXwing)
    }

    @Test
    fun `erzeugtes Bündel trägt den X-Wing-Schlüssel unverändert`() {
        val anna = Personenschluessel.erzeugen()
        val xwing = ByteArray(1216) { it.toByte() }
        val b = Personenbuendel.erzeugen(anna, KONTO_ANNA, 1, xwing)
        val geprueft = Personenbuendel.pruefen(b.signiert, KONTO_ANNA, anna.oeffentlich.identitaet)
        assertTrue(geprueft.kannXwing)
        assertArrayEquals(xwing, geprueft.verpackenXwing)
    }

    @Test
    fun `Bündel mit genau der Höchstgröße wird angenommen`() {
        val anna = Personenschluessel.erzeugen()
        val ohne = TinkHilfe.inhalt(anna, KONTO_ANNA).build().serializedSize
        // Feld 5 mit Länge: 1 Byte Tag, 2 Bytes Länge (ab 128).
        val xwing = ByteArray(Personenbuendel.MAX_INHALT - ohne - 3)
        val b = TinkHilfe.buendel(TinkHilfe.inhalt(anna, KONTO_ANNA).setVerpackenXwing(ByteString.copyFrom(xwing)), anna)
        assertEquals(Personenbuendel.MAX_INHALT, b.inhalt.size())
        assertDoesNotThrow { Personenbuendel.pruefen(b, KONTO_ANNA, anna.oeffentlich.identitaet) }
    }

    // KRITISCH (E-B3-1, B3-7): Der Server darf Anna keine fremden Schlüssel
    // unterschieben. Es gilt nur ein Bündel, das zu Konto-ID und gescanntem
    // Fingerabdruck passt und mit genau dem Prüfschlüssel darin signiert ist.
    @ParameterizedTest(name = "{0}")
    @MethodSource("ungueltigeBuendel")
    fun `lehnt ungültiges Bündel ab`(fall: Fall) {
        val anna = Personenschluessel.erzeugen()
        val mallory = Personenschluessel.erzeugen()
        val b = fall.bauen(anna, mallory)
        assertThrows<BuendelUngueltig> { Personenbuendel.pruefen(b, KONTO_ANNA, anna.oeffentlich.identitaet) }
    }

    @Test
    fun `lehnt Annas echtes Bündel unter anderer Konto-ID ab`() {
        val anna = Personenschluessel.erzeugen()
        val b = Personenbuendel.erzeugen(anna, KONTO_ANNA, 1).signiert
        assertThrows<BuendelUngueltig> { Personenbuendel.pruefen(b, KONTO_BEN, anna.oeffentlich.identitaet) }
    }

    @Test
    fun `lehnt Annas echtes Bündel für einen anderen Fingerabdruck ab`() {
        val anna = Personenschluessel.erzeugen()
        val b = Personenbuendel.erzeugen(anna, KONTO_ANNA, 1).signiert
        assertThrows<BuendelUngueltig> { Personenbuendel.pruefen(b, KONTO_ANNA, Personenschluessel.erzeugen().oeffentlich.identitaet) }
    }

    @Test
    fun `erzeugt kein Bündel mit Version unter 1`() {
        assertThrows<IllegalArgumentException> { Personenbuendel.erzeugen(Personenschluessel.erzeugen(), KONTO_ANNA, 0) }
    }

    // --- Nachfolger --------------------------------------------------------

    data class Folge(val name: String, val alt: Long, val neu: Long, val altXwing: Boolean, val neuXwing: Boolean) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("erlaubteFolgen")
    fun `nimmt erlaubten Nachfolger an`(f: Folge) {
        val anna = Personenschluessel.erzeugen()
        val alt = buendel(anna, f.alt, f.altXwing)
        val neu = if (f.alt == f.neu && f.altXwing == f.neuXwing) alt else buendel(anna, f.neu, f.neuXwing)
        assertDoesNotThrow { neu.pruefeNachfolgerVon(alt, ohneXwing = false) }
    }

    // KRITISCH (E-B3-1): Der Server kann ein älteres, echt signiertes Bündel
    // ausliefern. Nie eine kleinere Version, bei gleicher Version nur dieselben
    // Bytes, und ohne X-Wing ist es eine Herabstufung (erst mit E-B3-5).
    @ParameterizedTest(name = "{0}")
    @MethodSource("verboteneFolgen")
    fun `lehnt Rückschritt ab`(f: Folge) {
        val anna = Personenschluessel.erzeugen()
        val alt = buendel(anna, f.alt, f.altXwing)
        val neu = buendel(anna, f.neu, f.neuXwing)
        assertThrows<BuendelRueckschritt> { neu.pruefeNachfolgerVon(alt, ohneXwing = true) }
    }

    // KRITISCH (E-B3e-7): ohne X-Wing nur mit Zustimmung, und auch dann nicht älter.
    @Test
    fun `ein neueres Bündel ohne X-Wing gilt erst nach Zustimmung`() {
        val anna = Personenschluessel.erzeugen()
        val alt = buendel(anna, 2, true)
        val neu = buendel(anna, 3, false)
        assertThrows<KontaktOhneXwing> { neu.pruefeNachfolgerVon(alt, ohneXwing = false) }
        assertDoesNotThrow { neu.pruefeNachfolgerVon(alt, ohneXwing = true) }
    }

    @Test
    fun `lehnt gleiche Version mit anderem Inhalt ab`() {
        val anna = Personenschluessel.erzeugen()
        val alt = Personenbuendel.erzeugen(anna, KONTO_ANNA, 2)
        // Gleiche Version und Schlüssel, aber anderer Schlüssel zum Verpacken.
        val anders = TinkHilfe.inhalt(anna, KONTO_ANNA, 2)
            .setVerpackenKlassisch(ByteString.copyFrom(Personenschluessel.erzeugen().oeffentlich.verpackenBytes()))
        val neu = Personenbuendel.pruefen(TinkHilfe.buendel(anders, anna), KONTO_ANNA, anna.oeffentlich.identitaet)
        assertThrows<BuendelRueckschritt> { neu.pruefeNachfolgerVon(alt, ohneXwing = true) }
    }

    private fun buendel(person: Personenschluessel, version: Long, xwing: Boolean): Personenbuendel {
        val inhalt = TinkHilfe.inhalt(person, KONTO_ANNA, version)
        if (xwing) inhalt.setVerpackenXwing(ByteString.copyFrom(ByteArray(1216) { 7 }))
        return Personenbuendel.pruefen(TinkHilfe.buendel(inhalt, person), KONTO_ANNA, person.oeffentlich.identitaet)
    }

    companion object {
        @JvmStatic
        fun erlaubteFolgen() = listOf(
            Folge("nimmt höhere Version an", 1, 2, altXwing = false, neuXwing = false),
            Folge("nimmt Sprung in der Version an", 1, 9, altXwing = false, neuXwing = false),
            Folge("nimmt dasselbe Bündel noch einmal an", 4, 4, altXwing = true, neuXwing = true),
            Folge("nimmt Wechsel zu X-Wing an", 1, 2, altXwing = false, neuXwing = true),
            Folge("nimmt X-Wing in höherer Version an", 2, 3, altXwing = true, neuXwing = true),
        )

        @JvmStatic
        fun verboteneFolgen() = listOf(
            Folge("lehnt kleinere Version ab", 5, 4, altXwing = false, neuXwing = false),
            Folge("lehnt Version 1 nach Version 2 ab", 2, 1, altXwing = false, neuXwing = false),
            Folge("lehnt älteres Bündel ohne X-Wing ab", 3, 2, altXwing = true, neuXwing = false),
        )

        @JvmStatic
        fun ungueltigeBuendel() = listOf(
            Fall("lehnt Bündel ab, das eine andere Person signiert hat") { a, m ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA), m)
            },
            Fall("lehnt Bündel mit fremdem Prüfschlüssel ab, auch richtig signiert") { _, m ->
                TinkHilfe.buendel(TinkHilfe.inhalt(m, KONTO_ANNA), m)
            },
            Fall("lehnt Bündel mit Annas und einem fremden Prüfschlüssel ab") { a, m ->
                val zwei = TinkHilfe.zweiSchluessel(a.oeffentlich.pruefenBytes(), m.oeffentlich.pruefenBytes())
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).setPruefen(ByteString.copyFrom(zwei)), m)
            },
            Fall("lehnt Bündel mit zwei Schlüsseln zum Verpacken ab") { a, m ->
                val zwei = TinkHilfe.zweiSchluessel(a.oeffentlich.verpackenBytes(), m.oeffentlich.verpackenBytes())
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).setVerpackenKlassisch(ByteString.copyFrom(zwei)), a)
            },
            Fall("lehnt Bündel ohne Schlüssel zum Verpacken ab") { a, _ ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).clearVerpackenKlassisch(), a)
            },
            Fall("lehnt Schlüssel zum Verpacken mit anderen HPKE-Parametern ab") { a, _ ->
                val schwaecher = HpkeParameters.builder()
                    .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
                    .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
                    .setAeadId(HpkeParameters.AeadId.AES_128_GCM)
                    .setVariant(HpkeParameters.Variant.TINK)
                    .build()
                val oeffentlich = KeysetHandle.generateNew(schwaecher, Tink.konfiguration).publicKeysetHandle
                val bytes = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(oeffentlich, Tink.konfiguration)
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).setVerpackenKlassisch(ByteString.copyFrom(bytes)), a)
            },
            Fall("lehnt Prüfschlüssel als Schlüssel zum Verpacken ab") { a, _ ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).setVerpackenKlassisch(ByteString.copyFrom(a.oeffentlich.pruefenBytes())), a)
            },
            Fall("lehnt Schlüssel zum Verpacken als Prüfschlüssel ab") { a, _ ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).setPruefen(ByteString.copyFrom(a.oeffentlich.verpackenBytes())), a)
            },
            Fall("lehnt Bündel mit anderer Konto-ID im Inhalt ab") { a, _ ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_BEN), a)
            },
            Fall("lehnt Version 0 ab") { a, _ -> TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA, 0), a) },
            Fall("lehnt negative Version ab") { a, _ -> TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA, -1), a) },
            Fall("lehnt Signatur für einen anderen Zweck ab") { a, _ ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).build().toByteArray(), a, Signaturzweck.GERAETELOG)
            },
            Fall("lehnt veränderten Inhalt ab") { a, _ ->
                val echt = TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA), a)
                val inhalt = echt.inhalt.toByteArray()
                echt.toBuilder().setInhalt(ByteString.copyFrom(inhalt.kippe(inhalt.size - 1))).build()
            },
            Fall("lehnt veränderte Signatur ab") { a, _ ->
                val echt = TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA), a)
                val sig = echt.signatur.toByteArray()
                echt.toBuilder().setSignatur(ByteString.copyFrom(sig.kippe(sig.size - 1))).build()
            },
            Fall("lehnt leere Signatur ab") { a, _ ->
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA), a).toBuilder().clearSignatur().build()
            },
            Fall("lehnt Inhalt ab, der kein Bündel ist") { a, _ -> TinkHilfe.buendel(byteArrayOf(-1, -1, -1), a) },
            Fall("lehnt Inhalt über der Höchstgröße ab, auch richtig signiert") { a, _ ->
                val ohne = TinkHilfe.inhalt(a, KONTO_ANNA).build().serializedSize
                val xwing = ByteArray(Personenbuendel.MAX_INHALT - ohne - 2)
                TinkHilfe.buendel(TinkHilfe.inhalt(a, KONTO_ANNA).setVerpackenXwing(ByteString.copyFrom(xwing)), a)
            },
        )
    }
}
