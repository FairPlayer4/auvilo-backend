package com.avlreminder.protokoll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.security.MessageDigest

class FingerabdruckTest {

    @Test
    fun `Fingerabdruck hat 7 Gruppen und ist für dieselbe Person gleich`() {
        val anna = Personenschluessel.erzeugen()
        val fp = anna.oeffentlich.fingerabdruck()
        assertTrue(Regex("([0-9A-HJKMNP-TV-Z]{4}-){6}[0-9A-HJKMNP-TV-Z]{2}").matches(fp), fp)
        assertEquals(fp, anna.oeffentlich.fingerabdruck())
        assertEquals(anna.oeffentlich.identitaet, Personenschluessel.ausGeheimenBytes(anna.geheimeBytesEntpacken(), anna.geheimeBytesSignieren()).oeffentlich.identitaet)
    }

    @Test
    fun `verschiedene Personen haben verschiedene Fingerabdrücke`() {
        assertNotEquals(Personenschluessel.erzeugen().oeffentlich.identitaet, Personenschluessel.erzeugen().oeffentlich.identitaet)
    }

    // KRITISCH (E-B3-1): Der Fingerabdruck hängt nur am Prüfschlüssel. Kommt ein
    // anderer Schlüssel zum Verpacken dazu (X-Wing), müssen Kontakte nicht neu scannen.
    @Test
    fun `Fingerabdruck hängt nur am Prüfschlüssel, nicht am Schlüssel zum Verpacken`() {
        val anna = Personenschluessel.erzeugen()
        val andererVerpacken = OeffentlicherPersonenschluessel.ausBytes(
            pruefen = anna.oeffentlich.pruefenBytes(),
            verpacken = Personenschluessel.erzeugen().oeffentlich.verpackenBytes(),
        )
        assertEquals(anna.oeffentlich.identitaet, andererVerpacken.identitaet)
    }

    // KRITISCH: unabhängig nachgerechnet – SHA-256 über Zweck und den rohen
    // Ed25519-Schlüssel, die ersten 16 Bytes. Ändert jemand Zweck, Länge oder
    // Eingabe, wird dieser Test rot.
    @Test
    fun `Fingerabdruck ist SHA-256 über Zweck und rohen Ed25519-Schlüssel`() {
        val anna = Personenschluessel.erzeugen()
        val roh = TinkHilfe.ed25519Roh(anna.oeffentlich.pruefenBytes())
        val erwartet = MessageDigest.getInstance("SHA-256")
            .digest("avlreminder/fingerabdruck/v1\n".toByteArray() + roh)
            .copyOf(16)
        assertEquals(erwartet.toList(), anna.oeffentlich.identitaet.bytes().toList())
    }

    @ParameterizedTest(name = "liest {0}")
    @MethodSource("schreibweisen")
    fun `liest den Fingerabdruck in jeder üblichen Schreibweise`(name: String, umformen: (String) -> String) {
        val fp = Personenschluessel.erzeugen().oeffentlich.identitaet
        assertEquals(fp, Fingerabdruck.ausText(umformen(fp.text)), name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ungueltigeTexte")
    fun `lehnt ungültigen Fingerabdruck ab`(name: String, umformen: (String) -> String) {
        val fp = Personenschluessel.erzeugen().oeffentlich.identitaet
        assertThrows<IllegalArgumentException>(name) { Fingerabdruck.ausText(umformen(fp.text)) }
    }

    companion object {
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        @JvmStatic
        fun schreibweisen() = listOf(
            arrayOf("mit Bindestrichen", { t: String -> t }),
            arrayOf("ohne Bindestriche", { t: String -> t.replace("-", "") }),
        )

        @JvmStatic
        fun ungueltigeTexte() = listOf(
            arrayOf("lehnt ein Zeichen zu wenig ab", { t: String -> t.dropLast(1) }),
            arrayOf("lehnt ein Zeichen zu viel ab", { t: String -> t + "0" }),
            arrayOf("lehnt unerlaubtes Zeichen ab", { t: String -> "U" + t.drop(1) }),
            arrayOf("lehnt Kleinbuchstaben ab", { t: String -> "a" + t.drop(1).lowercase() }),
            // Das letzte Zeichen trägt nur 3 Bit; die 2 Füllbits müssen 0 sein, sonst
            // hätte derselbe Fingerabdruck zwei Schreibweisen.
            arrayOf("lehnt gesetzte Füllbits ab", { t: String -> t.dropLast(1) + ALPHABET[ALPHABET.indexOf(t.last()) + 1] }),
            arrayOf("lehnt leeren Text ab", { _: String -> "" }),
        )
    }
}
