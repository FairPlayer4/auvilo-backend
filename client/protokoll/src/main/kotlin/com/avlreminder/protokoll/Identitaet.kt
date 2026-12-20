package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.GeraeteLogArt

/** Wo ein Gerät den zuletzt geprüften Stand seines Geräte-Logs ablegt (gegen Rückschritt, E-B3-2). */
interface LogstandAblage {
    fun laden(): Logstand?

    fun speichern(stand: Logstand?)
}

/**
 * Was ein freigeschaltetes Gerät zum Teilen braucht (B3d-1): seinen Eintrag im
 * Geräte-Log (E-B3-2), den X-Wing-Schlüssel des Kontos (B3-9) und das eigene
 * Bündel auf dem Server (E-B3-1). App und Test-Client rufen [einrichten] nach der
 * Einrichtung und danach ab und zu auf; bestehende Geräte holen so ihren Eintrag
 * nach, und ein Gerät, das X-Wing neu kann (Update auf Android 17), trägt das ein.
 *
 * @param xwing das X-Wing der Plattform, oder null, wenn dieses Gerät es nicht kann
 *   (JVM, Android vor 17).
 */
class Identitaet(
    private val kontoId: String,
    private val geraetId: String,
    private val bund: Schluesselbund,
    private val log: GeraeteLogServer,
    private val personen: PersonenServer,
    private val xwingServer: XwingSchluesselServer,
    private val xwing: XwingPlattform?,
    private val stand: LogstandAblage,
) {
    /**
     * Der Stand danach: das geprüfte Log, das Bündel auf dem Server und der
     * X-Wing-Schlüssel des Kontos, falls dieses Gerät X-Wing kann und es einen gibt.
     */
    class Bereit(val log: Geraetelog, val buendel: Personenbuendel, val xwing: GeladenerXwingSchluessel?)

    /** Trägt dieses Gerät als freigeschaltet ein (mit `kann_xwing`) und bringt das Bündel auf Stand. */
    suspend fun einrichten(): Bereit = eintragen(geraetId, GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET, xwing != null)

    /**
     * Ein anderes Gerät wurde freigeschaltet oder gesperrt: eintragen (das
     * freischaltende Gerät signiert, E-B3-2) und das Bündel anpassen. Ob das andere
     * Gerät X-Wing kann, weiß nur es selbst: Steht es noch nicht im Log, gilt es bis
     * zu seinem eigenen [einrichten] als klassisch.
     */
    suspend fun anderesGeraet(andere: String, art: GeraeteLogArt): Bereit {
        require(andere != geraetId) { "Für dieses Gerät einrichten oder diesesGeraetSperren nehmen" }
        val bisher = Geraetelog.holen(log, kontoId, bund.person.oeffentlich, stand.laden())
        return eintragen(andere, art, bisher.geraete()[andere]?.kannXwing ?: false)
    }

    /**
     * Trägt die Sperre dieses Geräts ein, bevor der Server die Sitzung beendet
     * (danach darf es nicht mehr schreiben). Ein nicht freigeschaltetes Gerät darf
     * nicht ins Log; dort steht es dann auch nicht als freigeschaltet. Das Bündel
     * bringt das nächste andere Gerät auf Stand.
     */
    suspend fun diesesGeraetSperren() {
        try {
            val neu = Geraetelog.eintragen(
                log, kontoId, bund.person, geraetId, GeraeteLogArt.GERAETE_LOG_ART_GESPERRT, xwing != null, stand.laden(),
            )
            stand.speichern(neu.stand)
        } catch (_: GeraetNichtFreigeschaltet) {
            // Nichts einzutragen.
        }
    }

    /** Holt und prüft das Log und vergleicht es mit der Geräteliste des Servers (E-B3-2: Hinweis, nicht folgen). */
    suspend fun abweichungen(serverFreigeschaltet: Set<String>): Abweichung {
        val geprueft = Geraetelog.holen(log, kontoId, bund.person.oeffentlich, stand.laden())
        stand.speichern(geprueft.stand)
        return geprueft.abweichungen(serverFreigeschaltet)
    }

    private suspend fun eintragen(id: String, art: GeraeteLogArt, kannXwing: Boolean): Bereit {
        val neu = Geraetelog.eintragen(log, kontoId, bund.person, id, art, kannXwing, stand.laden())
        stand.speichern(neu.stand)
        // KRITISCH (B3-9): Der X-Wing-Schlüssel kommt nur ins Bündel, solange laut
        // Log alle freigeschalteten Geräte X-Wing können; sonst könnte ein älteres
        // Gerät der Person Umschläge für sie nicht öffnen. Ein Gerät ohne X-Wing
        // erzeugt nie einen. Kann dieses Gerät X-Wing, das Konto aber gerade nicht,
        // holt es einen vorhandenen trotzdem: für Umschläge aus der Zeit davor.
        val alle = neu.alleKoennenXwing()
        val schluessel = when {
            xwing == null -> null
            alle -> XwingSchluessel.besorgen(bund.tresor, kontoId, xwingServer, xwing)
            else -> XwingSchluessel.holen(bund.tresor, kontoId, xwingServer, xwing)
        }
        val oeffentlich = if (alle) schluessel?.verfahren?.oeffentlich else null
        val buendel = Kontakte.eigenesVeroeffentlichen(bund.person, kontoId, personen, oeffentlich)
        return Bereit(neu, buendel, schluessel)
    }
}
