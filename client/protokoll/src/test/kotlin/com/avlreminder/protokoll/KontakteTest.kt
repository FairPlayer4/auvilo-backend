package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelInhalt
import com.google.protobuf.ByteString
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class KontakteTest {

    /** Server im Speicher mit seiner Regel: nur höhere Versionen. */
    class FalscherServer : PersonenServer {
        val buendel = mutableMapOf<String, Buendel>()
        var veroeffentlicht = 0

        /** Läuft vor dem Veröffentlichen, z. B. ein anderes Gerät, das schneller ist. */
        var vorDemVeroeffentlichen: (() -> Unit)? = null

        override suspend fun buendelHolen(kontoId: String) = buendel[kontoId]

        override suspend fun buendelVeroeffentlichen(buendel: Buendel) {
            vorDemVeroeffentlichen?.invoke()
            val inhalt = BuendelInhalt.parseFrom(buendel.inhalt)
            val alt = this.buendel[inhalt.kontoId]?.let { BuendelInhalt.parseFrom(it.inhalt).version } ?: 0
            if (inhalt.version <= alt) throw BuendelVersionVeraltet()
            veroeffentlicht++
            this.buendel[inhalt.kontoId] = buendel
        }
    }

    class Ablage : KontaktAblage {
        var kontakte = listOf<GespeicherterKontakt>()

        override fun laden() = kontakte

        override fun speichern(kontakte: List<GespeicherterKontakt>) {
            this.kontakte = kontakte
        }
    }

    private val ben = Personenschluessel.erzeugen()
    private val anna = Personenschluessel.erzeugen()
    private val server = FalscherServer()
    private val ablage = Ablage()

    /** Bens Kontakte; Anna hat ihr Bündel in [version] veröffentlicht. */
    private fun kontakte(version: Long = 1): Kontakte {
        server.buendel[KONTO_ANNA] = Personenbuendel.erzeugen(anna, KONTO_ANNA, version).signiert
        return Kontakte(KONTO_BEN, ablage, server)
    }

    private val annasCode get() = Kontaktcode(KONTO_ANNA, anna.oeffentlich.identitaet)

    // --- Kontaktcode -------------------------------------------------------

    @Test
    fun `Kontaktcode übersteht Text hin und zurück`() {
        val code = annasCode
        assertEquals(code, Kontaktcode.lesen(code.text))
        assertEquals(code, Kontaktcode.lesen(" ${code.text}\n"))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ungueltigeCodes")
    fun `lehnt ungültigen Kontaktcode ab`(name: String, umformen: (String) -> String) {
        val text = umformen(annasCode.text)
        assertThrows<KontaktcodeUngueltig>(name) { Kontaktcode.lesen(text) }
    }

    // --- Hinzufügen --------------------------------------------------------

    @Test
    fun `nimmt gescannten Kontakt auf`() = runBlocking {
        val k = kontakte(version = 2)
        val ergebnis = k.hinzufuegen(annasCode)
        assertInstanceOf(Kontakte.Hinzugefuegt.Neu::class.java, ergebnis)
        assertEquals(listOf(KONTO_ANNA to 2L), k.alle().map { it.kontoId to it.version })
        assertEquals(anna.oeffentlich.identitaet, k.alle().single().fingerabdruck)
    }

    @Test
    fun `erneuter Scan desselben Kontakts ersetzt nichts Falsches`() = runBlocking {
        val k = kontakte()
        k.hinzufuegen(annasCode)
        assertInstanceOf(Kontakte.Hinzugefuegt.Bekannt::class.java, k.hinzufuegen(annasCode))
        assertEquals(1, k.alle().size)
    }

    @Test
    fun `Scan mit neuem Fingerabdruck ersetzt den Kontakt`() = runBlocking {
        val k = kontakte()
        k.hinzufuegen(annasCode)
        // Anna hat neu eingerichtet (neue Schlüssel) und zeigt Ben den neuen Code.
        val neueAnna = Personenschluessel.erzeugen()
        server.buendel[KONTO_ANNA] = Personenbuendel.erzeugen(neueAnna, KONTO_ANNA, 2).signiert
        val ergebnis = k.hinzufuegen(Kontaktcode(KONTO_ANNA, neueAnna.oeffentlich.identitaet))
        assertEquals(anna.oeffentlich.identitaet, (ergebnis as Kontakte.Hinzugefuegt.Ersetzt).alterFingerabdruck)
        assertEquals(neueAnna.oeffentlich.identitaet, k.alle().single().fingerabdruck)
    }

    // KRITISCH (E-B3-3, B3-7): Ein Kontakt entsteht nur mit dem Bündel, das zum
    // gescannten Fingerabdruck passt; sonst bleibt die Ablage unverändert.
    @Test
    fun `lehnt Kontakt ab, wenn der Server ein fremdes Bündel liefert`() = runBlocking {
        val k = kontakte()
        val mallory = Personenschluessel.erzeugen()
        server.buendel[KONTO_ANNA] = Personenbuendel.erzeugen(mallory, KONTO_ANNA, 5).signiert
        assertThrows<BuendelUngueltig> { k.hinzufuegen(annasCode) }
        assertEquals(emptyList<GespeicherterKontakt>(), ablage.kontakte)
    }

    @Test
    fun `lehnt Kontakt ohne Bündel auf dem Server ab`() = runBlocking {
        val k = Kontakte(KONTO_BEN, ablage, server)
        assertThrows<BuendelFehlt> { k.hinzufuegen(annasCode) }
        assertEquals(emptyList<GespeicherterKontakt>(), ablage.kontakte)
    }

    @Test
    fun `lehnt das eigene Konto als Kontakt ab`() = runBlocking {
        val k = kontakte()
        server.buendel[KONTO_BEN] = Personenbuendel.erzeugen(ben, KONTO_BEN, 1).signiert
        assertThrows<KontaktcodeUngueltig> { k.hinzufuegen(Kontaktcode(KONTO_BEN, ben.oeffentlich.identitaet)) }
        assertEquals(emptyList<GespeicherterKontakt>(), ablage.kontakte)
    }

    // KRITISCH (E-B3-1): Auch ein erneuter Scan nimmt kein älteres Bündel an.
    @Test
    fun `lehnt beim erneuten Scan ein älteres Bündel ab`() = runBlocking {
        val k = kontakte(version = 3)
        k.hinzufuegen(annasCode)
        server.buendel[KONTO_ANNA] = Personenbuendel.erzeugen(anna, KONTO_ANNA, 2).signiert
        assertThrows<BuendelRueckschritt> { k.hinzufuegen(annasCode) }
        assertEquals(3, k.alle().single().version)
    }

    // --- Aktualisieren -----------------------------------------------------

    @Test
    fun `holt eine neuere Version eines Kontakts`() = runBlocking {
        val k = kontakte(version = 1)
        k.hinzufuegen(annasCode)
        server.buendel[KONTO_ANNA] = Personenbuendel.erzeugen(anna, KONTO_ANNA, 4).signiert
        assertEquals(4, k.aktualisieren(KONTO_ANNA).version)
        assertEquals(4, k.alle().single().version)
    }

    data class Rueckfall(val name: String, val ersetzen: (anna: Personenschluessel) -> Buendel, val fehler: Class<out Exception>) {
        override fun toString() = name
    }

    // KRITISCH (E-B3-1): Beim Aktualisieren gilt der Fingerabdruck aus dem Scan
    // und das zuletzt gesehene Bündel; bei einem Fehler bleibt das alte.
    @ParameterizedTest(name = "{0}")
    @MethodSource("ungueltigeAktualisierungen")
    fun `lehnt ungültige Aktualisierung ab und behält das alte Bündel`(fall: Rueckfall) = runBlocking {
        val k = Kontakte(KONTO_BEN, ablage, server)
        server.buendel[KONTO_ANNA] = mitXwing(anna, 3)
        k.hinzufuegen(annasCode)
        val vorher = ablage.kontakte
        server.buendel[KONTO_ANNA] = fall.ersetzen(anna)
        val e = assertThrows<Exception> { k.aktualisieren(KONTO_ANNA) }
        assertInstanceOf(fall.fehler, e)
        assertSame(vorher, ablage.kontakte)
    }

    @Test
    fun `lehnt Aktualisieren eines unbekannten Kontakts ab`() = runBlocking {
        val k = kontakte()
        assertThrows<NoSuchElementException> { k.aktualisieren(KONTO_ANNA) }
        Unit
    }

    @Test
    fun `lehnt veränderte Ablage ab`() = runBlocking {
        val k = kontakte()
        k.hinzufuegen(annasCode)
        val mallory = Personenschluessel.erzeugen()
        val echt = ablage.kontakte.single()
        ablage.kontakte = listOf(GespeicherterKontakt(echt.kontoId, echt.fingerabdruck, Personenbuendel.erzeugen(mallory, KONTO_ANNA, 9).signiert.toByteArray()))
        assertThrows<BuendelUngueltig> { k.alle() }
        Unit
    }

    // --- Eigenes Bündel ----------------------------------------------------

    @Test
    fun `veröffentlicht das eigene Bündel einmal`() = runBlocking {
        val b = Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server)
        assertEquals(1, b.version)
        Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server)
        assertEquals(1, server.veroeffentlicht)
    }

    @Test
    fun `veröffentlicht nach neuen Schlüsseln die nächste Version`() = runBlocking {
        Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server)
        val neu = Kontakte.eigenesVeroeffentlichen(Personenschluessel.erzeugen(), KONTO_ANNA, server)
        assertEquals(2, neu.version)
        assertEquals(2, server.veroeffentlicht)
    }

    @Test
    fun `ersetzt ein ungültiges Bündel auf dem Server`() = runBlocking {
        server.buendel[KONTO_ANNA] = TinkHilfe.buendel(TinkHilfe.inhalt(anna, KONTO_ANNA, 7), Personenschluessel.erzeugen())
        assertEquals(8, Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server).version)
        assertEquals(anna.oeffentlich.identitaet, Personenbuendel.pruefen(server.buendel.getValue(KONTO_ANNA), KONTO_ANNA, anna.oeffentlich.identitaet).fingerabdruck)
    }

    @Test
    fun `veröffentlicht nach einem schnelleren Gerät erneut`() = runBlocking {
        val anderesGeraet = Personenschluessel.erzeugen()
        server.vorDemVeroeffentlichen = {
            server.vorDemVeroeffentlichen = null
            server.buendel[KONTO_ANNA] = Personenbuendel.erzeugen(anderesGeraet, KONTO_ANNA, 1).signiert
        }
        assertEquals(2, Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server).version)
    }

    class XwingWechsel(val name: String, val vorher: ByteArray?, val nachher: ByteArray?) {
        override fun toString() = name
    }

    // KRITISCH (B3-9): Ändert sich der X-Wing-Schlüssel (dazu, anders, weg), kommt
    // eine neue Version; sonst bliebe ein Bündel, das nicht zu den Geräten passt.
    @ParameterizedTest(name = "{0}")
    @MethodSource("xwingWechsel")
    fun `veröffentlicht neu, wenn sich der X-Wing-Schlüssel ändert`(fall: XwingWechsel) = runBlocking {
        Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server, fall.vorher)
        val neu = Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server, fall.nachher)
        assertEquals(2, neu.version)
        assertEquals(fall.nachher?.toList(), Personenbuendel.pruefen(server.buendel.getValue(KONTO_ANNA), KONTO_ANNA, anna.oeffentlich.identitaet).verpackenXwing?.toList())
    }

    @Test
    fun `veröffentlicht mit gleichem X-Wing-Schlüssel nicht erneut`() = runBlocking {
        val xwing = ErsatzXwing().oeffentlich
        Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server, xwing)
        val b = Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server, xwing.copyOf())
        assertEquals(1, b.version)
        assertEquals(1, server.veroeffentlicht)
    }

    @Test
    fun `gibt nach drei Konflikten auf`() = runBlocking {
        server.vorDemVeroeffentlichen = { throw BuendelVersionVeraltet() }
        assertThrows<BuendelVersionVeraltet> { Kontakte.eigenesVeroeffentlichen(anna, KONTO_ANNA, server) }
        Unit
    }

    companion object {
        @JvmStatic
        fun xwingWechsel(): List<XwingWechsel> {
            val a = ErsatzXwing().oeffentlich
            val b = ErsatzXwing().oeffentlich
            return listOf(
                XwingWechsel("X-Wing kommt dazu", null, a),
                XwingWechsel("anderer X-Wing-Schlüssel", a, b),
                XwingWechsel("X-Wing fällt weg (älteres Gerät dazu)", a, null),
            )
        }

        private fun mitXwing(p: Personenschluessel, version: Long): Buendel =
            TinkHilfe.buendel(TinkHilfe.inhalt(p, KONTO_ANNA, version).setVerpackenXwing(ByteString.copyFrom(ByteArray(1216) { 7 })), p)

        @JvmStatic
        fun ungueltigeAktualisierungen() = listOf(
            Rueckfall("lehnt älteres Bündel ab", { a -> mitXwing(a, 2) }, BuendelRueckschritt::class.java),
            Rueckfall("lehnt verschwundenen X-Wing-Schlüssel ab", { a -> Personenbuendel.erzeugen(a, KONTO_ANNA, 4).signiert }, BuendelRueckschritt::class.java),
            Rueckfall("lehnt Bündel einer anderen Person ab", { _ ->
                val m = Personenschluessel.erzeugen()
                mitXwing(m, 9)
            }, BuendelUngueltig::class.java),
            Rueckfall("lehnt fehlendes Bündel ab", { _ -> Buendel.getDefaultInstance() }, BuendelUngueltig::class.java),
        )

        @JvmStatic
        fun ungueltigeCodes() = listOf(
            arrayOf("lehnt anderes Präfix ab", { t: String -> t.replace("avlr-kontakt:", "avlr-kontakte:") }),
            arrayOf("lehnt unbekannte Formatversion ab", { t: String -> t.replace(":1:", ":2:") }),
            arrayOf("lehnt fehlenden Teil ab", { t: String -> t.substringBeforeLast(":") }),
            arrayOf("lehnt zusätzlichen Teil ab", { t: String -> "$t:x" }),
            arrayOf("lehnt Konto-ID in Großbuchstaben ab", { t: String -> t.replace(KONTO_ANNA, KONTO_ANNA.uppercase()) }),
            arrayOf("lehnt zu kurze Konto-ID ab", { t: String -> t.replace(KONTO_ANNA, KONTO_ANNA.drop(1)) }),
            arrayOf("lehnt abgeschnittenen Fingerabdruck ab", { t: String -> t.dropLast(1) }),
            arrayOf("lehnt Fingerabdruck mit unerlaubtem Zeichen ab", { t: String -> t.dropLast(1) + "U" }),
            arrayOf("lehnt leeren Text ab", { _: String -> "" }),
        )
    }
}
