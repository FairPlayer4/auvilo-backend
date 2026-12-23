package com.avlreminder.protokoll

import java.security.GeneralSecurityException

/** Der Platz für den X-Wing-Schlüssel des eigenen Kontos auf dem Server (schluessel.proto). */
interface XwingSchluesselServer {
    /** Das Chiffrat, oder null, wenn noch keiner abgelegt ist. */
    suspend fun holen(): ByteArray?

    /** @throws XwingSchluesselVorhanden wenn das Konto schon einen hat (already_exists). */
    suspend fun ablegen(chiffrat: ByteArray)
}

/** Das Konto hat schon einen X-Wing-Schlüssel; ein Gerät übernimmt ihn, statt ihn zu ersetzen. */
class XwingSchluesselVorhanden : Exception("Das Konto hat schon einen X-Wing-Schlüssel")

/**
 * Was die Plattform für X-Wing liefert: die App ab Android 17 über Tink (Frage 5).
 * Auf der JVM gibt es das nicht; die Tests nehmen ein anderes HPKE-Verfahren.
 */
interface XwingPlattform {
    /** Ein neues privates X-Wing-Keyset (Tink, Binärformat mit geheimem Teil). */
    fun erzeugen(): ByteArray

    /** @throws GeneralSecurityException wenn [privat] kein passendes Keyset ist. */
    fun laden(privat: ByteArray): XwingVerfahren
}

/** Der X-Wing-Schlüssel des Kontos: [privat] zum Ablegen auf dem Gerät, [verfahren] zum Benutzen. */
class GeladenerXwingSchluessel(val privat: ByteArray, val verfahren: XwingVerfahren)

/**
 * Ablage des privaten X-Wing-Schlüssels (B3-9, Weg A in docs/b3-entwurf.md): mit dem
 * Tresorschlüssel verschlüsselt in einem Platz auf dem Server, je Konto nur einmal.
 * Den Tresorschlüssel hat jedes eigene Gerät, auch nach einer Wiederherstellung;
 * das Schlüssel-Backup bleibt dafür unverändert.
 */
object XwingSchluessel {
    /** Versuche, wenn der Platz zwischen Ablegen und Holen gelöscht wird (Neuanfang). */
    private const val VERSUCHE = 3

    /** Verschlüsselt [privat] für den Platz auf dem Server, gebunden an [kontoId]. */
    fun verschluesseln(privat: ByteArray, tresor: SymmetrischerSchluessel, kontoId: String): ByteArray =
        tresor.verschluesseln(privat, zugehoerig(kontoId))

    /**
     * KRITISCH: Gibt den Schlüssel nur zurück, wenn [chiffrat] mit diesem Tresor
     * für genau dieses Konto verschlüsselt und nicht verändert wurde; sonst
     * [EntschluesselnFehlgeschlagen].
     */
    fun entschluesseln(chiffrat: ByteArray, tresor: SymmetrischerSchluessel, kontoId: String): ByteArray =
        tresor.entschluesseln(chiffrat, zugehoerig(kontoId))

    /**
     * Holt den X-Wing-Schlüssel des Kontos; gibt es noch keinen, erzeugt die
     * Plattform einen, und er wird abgelegt. Das Gerät veröffentlicht den
     * öffentlichen Teil erst danach im Bündel.
     *
     * KRITISCH: Gibt es schon einen, nimmt das Gerät ihn und nie einen eigenen,
     * auch wenn ein anderes Gerät zwischen Holen und Ablegen schneller war. Sonst
     * hätten zwei Geräte derselben Person verschiedene Schlüssel, und eins
     * könnte die Umschläge für die Person nicht öffnen. Lässt sich der
     * vorhandene nicht öffnen, ist das ein Fehler ([EntschluesselnFehlgeschlagen]);
     * ersetzt wird er nie.
     *
     * @throws XwingSchluesselVorhanden wenn der Platz mehrmals hintereinander
     *   belegt gemeldet wird und danach doch leer ist.
     */
    suspend fun besorgen(
        tresor: SymmetrischerSchluessel,
        kontoId: String,
        server: XwingSchluesselServer,
        plattform: XwingPlattform,
    ): GeladenerXwingSchluessel {
        repeat(VERSUCHE) {
            server.holen()?.let { return oeffnen(it, tresor, kontoId, plattform) }
            val neu = plattform.erzeugen()
            val geladen = GeladenerXwingSchluessel(neu, plattform.laden(neu))
            try {
                server.ablegen(verschluesseln(neu, tresor, kontoId))
                return geladen
            } catch (_: XwingSchluesselVorhanden) {
                // Ein anderes Gerät war schneller: dessen Schlüssel holen.
            }
        }
        throw XwingSchluesselVorhanden()
    }

    /**
     * Holt den X-Wing-Schlüssel des Kontos, ohne einen zu erzeugen: für ein Gerät,
     * das X-Wing kann, während das Bündel klassisch ist (ein anderes Gerät kann es
     * nicht, B3-9). Umschläge aus der Zeit davor öffnet es damit weiter.
     *
     * @return null, wenn das Konto noch keinen hat.
     */
    suspend fun holen(
        tresor: SymmetrischerSchluessel,
        kontoId: String,
        server: XwingSchluesselServer,
        plattform: XwingPlattform,
    ): GeladenerXwingSchluessel? = server.holen()?.let { oeffnen(it, tresor, kontoId, plattform) }

    private fun oeffnen(
        chiffrat: ByteArray,
        tresor: SymmetrischerSchluessel,
        kontoId: String,
        plattform: XwingPlattform,
    ): GeladenerXwingSchluessel {
        val privat = entschluesseln(chiffrat, tresor, kontoId)
        val verfahren = try {
            plattform.laden(privat)
        } catch (e: GeneralSecurityException) {
            throw EntschluesselnFehlgeschlagen("Abgelegter X-Wing-Schlüssel ist kein gültiges Keyset", e)
        }
        return GeladenerXwingSchluessel(privat, verfahren)
    }

    private fun zugehoerig(kontoId: String): ByteArray = (Zweck.XWING_SCHLUESSEL + kontoId).toByteArray()
}
