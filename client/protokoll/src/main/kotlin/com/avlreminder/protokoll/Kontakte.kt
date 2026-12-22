package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Buendel

/** Der Server hat inzwischen ein Bündel mit dieser oder höherer Version (failed_precondition). */
class BuendelVersionVeraltet : Exception("Bündel wurde inzwischen von einem anderen Gerät veröffentlicht")

/** Zu dieser Konto-ID gibt es auf dem Server kein Bündel. */
class BuendelFehlt(kontoId: String) : Exception("Kein Bündel für Konto $kontoId")

/** Die Zeile aus dem QR-Code ist keine gültige Kontaktzeile. */
class KontaktcodeUngueltig(grund: String) : Exception(grund)

/** Die Bündel aller Personen auf dem Server (PersonenDienst, personen.proto). */
interface PersonenServer {
    /** Das Bündel zu [kontoId], oder null, wenn es keins gibt. */
    suspend fun buendelHolen(kontoId: String): Buendel?

    /** @throws BuendelVersionVeraltet wenn die Version nicht höher ist als die gespeicherte. */
    suspend fun buendelVeroeffentlichen(buendel: Buendel)
}

/**
 * Inhalt des QR-Codes (E-B3-3): Formatversion, Konto-ID, Fingerabdruck.
 * Als Text: `avlr-kontakt:1:<konto-id>:<fingerabdruck ohne Bindestriche>`.
 * Nicht signiert: Wer den Code sieht, sieht ihn beim Gegenüber auf dem Gerät.
 */
data class Kontaktcode(val kontoId: String, val fingerabdruck: Fingerabdruck) {
    init {
        require(KONTO_ID.matches(kontoId)) { "Konto-ID ungültig" }
    }

    val text: String get() = "$PRAEFIX$FORMAT:$kontoId:${fingerabdruck.kompakt}"

    override fun toString() = text

    companion object {
        private const val PRAEFIX = "avlr-kontakt:"
        private const val FORMAT = 1
        private val KONTO_ID = Regex("[0-9a-f]{32}")

        /** @throws KontaktcodeUngueltig wenn [text] keine Kontaktzeile ist. */
        fun lesen(text: String): Kontaktcode {
            val teile = text.trim().split(":")
            if (teile.size != 4 || "${teile[0]}:" != PRAEFIX) throw KontaktcodeUngueltig("keine Kontaktzeile")
            if (teile[1] != FORMAT.toString()) throw KontaktcodeUngueltig("Format ${teile[1]} unbekannt")
            if (!KONTO_ID.matches(teile[2])) throw KontaktcodeUngueltig("Konto-ID ungültig")
            val fp = try {
                Fingerabdruck.ausText(teile[3])
            } catch (e: IllegalArgumentException) {
                throw KontaktcodeUngueltig(e.message ?: "Fingerabdruck ungültig")
            }
            return Kontaktcode(teile[2], fp)
        }
    }
}

/** Wie ein Kontakt abgelegt wird: das zuletzt geprüfte Bündel und der Fingerabdruck aus dem QR-Code. */
class GespeicherterKontakt(val kontoId: String, val fingerabdruck: String, val buendel: ByteArray)

/** Wo die Kontakte liegen: nur auf den eigenen Geräten (E-B3-3). */
interface KontaktAblage {
    fun laden(): List<GespeicherterKontakt>

    fun speichern(kontakte: List<GespeicherterKontakt>)
}

/**
 * Die Kontakte dieser Person (E-B3-3): je Kontakt das zuletzt geprüfte Bündel.
 * Ein Kontakt entsteht nur über den QR-Code, also persönlich.
 */
class Kontakte(
    private val eigeneKontoId: String,
    private val ablage: KontaktAblage,
    private val server: PersonenServer,
) {
    /** Ergebnis von [hinzufuegen]. */
    sealed interface Hinzugefuegt {
        val buendel: Personenbuendel

        class Neu(override val buendel: Personenbuendel) : Hinzugefuegt

        /** Kontakt war schon da, mit demselben Fingerabdruck; Bündel ggf. neuer. */
        class Bekannt(override val buendel: Personenbuendel) : Hinzugefuegt

        /** Kontakt war mit einem anderen Fingerabdruck da; der neue Scan gilt. */
        class Ersetzt(override val buendel: Personenbuendel, val alterFingerabdruck: Fingerabdruck) : Hinzugefuegt
    }

    /**
     * Alle Kontakte, mit erneut geprüftem Bündel.
     *
     * @throws BuendelUngueltig wenn die Ablage verändert wurde.
     */
    fun alle(): List<Personenbuendel> = ablage.laden().map { it.geprueft() }

    /**
     * Nimmt einen gescannten Kontakt auf: Bündel vom Server holen und gegen den
     * QR-Code prüfen.
     *
     * KRITISCH: Gespeichert wird nur ein Bündel, das zum gescannten Fingerabdruck
     * passt ([Personenbuendel.pruefen]). War der Kontakt mit demselben
     * Fingerabdruck schon da, darf das Bündel nicht älter sein als das bekannte.
     *
     * @throws KontaktcodeUngueltig wenn es die eigene Kontaktzeile ist.
     * @throws BuendelFehlt wenn die Person (noch) kein Bündel veröffentlicht hat.
     * @throws BuendelUngueltig wenn es nicht zum QR-Code passt.
     * @throws BuendelRueckschritt wenn es älter ist als das bekannte.
     * @throws KontaktOhneXwing wie bei [aktualisieren].
     */
    suspend fun hinzufuegen(code: Kontaktcode, ohneXwing: Boolean = false): Hinzugefuegt {
        if (code.kontoId == eigeneKontoId) throw KontaktcodeUngueltig("Das ist die eigene Kontaktzeile")
        val neu = holen(code.kontoId, code.fingerabdruck)
        val liste = ablage.laden()
        val alt = liste.find { it.kontoId == code.kontoId }?.geprueft()
        val ergebnis = when {
            alt == null -> Hinzugefuegt.Neu(neu)
            alt.fingerabdruck == neu.fingerabdruck -> {
                neu.pruefeNachfolgerVon(alt, ohneXwing)
                Hinzugefuegt.Bekannt(neu)
            }
            else -> Hinzugefuegt.Ersetzt(neu, alt.fingerabdruck)
        }
        ablegen(liste, neu)
        return ergebnis
    }

    /**
     * Holt das Bündel eines bekannten Kontakts neu (z. B. weil er X-Wing bekommt).
     *
     * KRITISCH: Gegen den Fingerabdruck aus dem QR-Code und das bekannte Bündel
     * ([Personenbuendel.pruefeNachfolgerVon]); bei einem Fehler bleibt das alte.
     *
     * @param ohneXwing nur nach ausdrücklicher Zustimmung der Person an diesem Gerät
     *   (E-B3e-7): nimmt auch ein Bündel an, dem der X-Wing-Schlüssel jetzt fehlt.
     * @throws NoSuchElementException wenn es den Kontakt nicht gibt.
     * @throws KontaktOhneXwing wenn der X-Wing-Schlüssel fehlt und niemand zugestimmt hat.
     */
    suspend fun aktualisieren(kontoId: String, ohneXwing: Boolean = false): Personenbuendel {
        val liste = ablage.laden()
        val alt = liste.find { it.kontoId == kontoId }?.geprueft() ?: throw NoSuchElementException("Kein Kontakt $kontoId")
        val neu = holen(kontoId, alt.fingerabdruck)
        neu.pruefeNachfolgerVon(alt, ohneXwing)
        ablegen(liste, neu)
        return neu
    }

    private suspend fun holen(kontoId: String, fingerabdruck: Fingerabdruck): Personenbuendel {
        val buendel = server.buendelHolen(kontoId) ?: throw BuendelFehlt(kontoId)
        return Personenbuendel.pruefen(buendel, kontoId, fingerabdruck)
    }

    private fun ablegen(liste: List<GespeicherterKontakt>, neu: Personenbuendel) {
        val eintrag = GespeicherterKontakt(neu.kontoId, neu.fingerabdruck.text, neu.signiert.toByteArray())
        ablage.speichern(liste.filter { it.kontoId != neu.kontoId } + eintrag)
    }

    private fun GespeicherterKontakt.geprueft(): Personenbuendel =
        Personenbuendel.pruefen(Buendel.parseFrom(buendel), kontoId, Fingerabdruck.ausText(fingerabdruck))

    companion object {
        /** Versuche beim Veröffentlichen, wenn ein anderes Gerät gleichzeitig veröffentlicht. */
        private const val VERSUCHE = 3

        /**
         * Sorgt dafür, dass auf dem Server das Bündel mit den Schlüsseln von
         * [person] liegt (nach der Einrichtung, E-B3-1). Liegt dort schon ein
         * gültiges mit denselben Schlüsseln, bleibt es; sonst kommt eins mit der
         * nächsten Version.
         *
         * @param xwingOeffentlich der öffentliche X-Wing-Schlüssel
         *   ([XwingVerfahren.oeffentlich]), aber nur, solange laut Geräte-Log alle
         *   Geräte X-Wing können ([Geraetelog.alleKoennenXwing], B3-9); sonst null.
         *   Fehlt er in einem Bündel, das ihn hatte, gilt das bei den Kontakten als
         *   Herabstufung (E-B3-1).
         * @return das Bündel, das jetzt auf dem Server liegt.
         */
        suspend fun eigenesVeroeffentlichen(
            person: Personenschluessel,
            kontoId: String,
            server: PersonenServer,
            xwingOeffentlich: ByteArray? = null,
        ): Personenbuendel {
            repeat(VERSUCHE) {
                val aktuell = server.buendelHolen(kontoId)
                if (aktuell != null) {
                    val gueltig = try {
                        Personenbuendel.pruefen(aktuell, kontoId, person.oeffentlich.identitaet)
                    } catch (_: BuendelUngueltig) {
                        null
                    }
                    if (gueltig != null && gleicheSchluessel(gueltig, person, xwingOeffentlich)) return gueltig
                }
                val version = Math.addExact(aktuell?.let { Personenbuendel.versionUngeprueft(it) } ?: 0, 1)
                val neu = Personenbuendel.erzeugen(person, kontoId, version, xwingOeffentlich)
                try {
                    server.buendelVeroeffentlichen(neu.signiert)
                    return neu
                } catch (_: BuendelVersionVeraltet) {
                    // Ein anderes Gerät war schneller: neu lesen.
                }
            }
            throw BuendelVersionVeraltet()
        }

        // KRITISCH: Auch der X-Wing-Schlüssel muss passen, sonst bliebe ein Bündel
        // mit einem anderen (oder ohne, obwohl jetzt alle Geräte X-Wing können).
        private fun gleicheSchluessel(b: Personenbuendel, person: Personenschluessel, xwing: ByteArray?) =
            (b.verpackenXwing ?: ByteArray(0)).contentEquals(xwing ?: ByteArray(0)) &&
                b.schluessel.pruefenBytes().contentEquals(person.oeffentlich.pruefenBytes()) &&
                b.schluessel.verpackenBytes().contentEquals(person.oeffentlich.verpackenBytes())
    }
}
