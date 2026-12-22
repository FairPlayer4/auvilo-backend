package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelInhalt
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException

/** Ein Bündel vom Server ist nicht das, was es sein soll (E-B3-1). */
class BuendelUngueltig(grund: String, ursache: Throwable? = null) : Exception(grund, ursache)

/**
 * Ein neues Bündel passt nicht zu dem, das wir von dieser Person schon kennen:
 * ältere Version oder andere Bytes bei gleicher Version (E-B3-1).
 */
class BuendelRueckschritt(grund: String) : Exception(grund)

/**
 * Ein Kontakt hat ein neues, gültig signiertes Bündel ohne X-Wing-Schlüssel
 * (E-B3e-7), meist wegen eines älteren Geräts. Das ist kein Fehler des Servers:
 * Fälschen kann er es nicht. Neue Freigaben wären nur klassisch verschlüsselt;
 * darum gilt es erst, wenn die Person zustimmt.
 */
class KontaktOhneXwing(val kontoId: String, version: Long) : Exception("$kontoId hat in Version $version keinen X-Wing-Schlüssel mehr")

/**
 * Das geprüfte Bündel einer Person (E-B3-1, signiert.proto): ihre öffentlichen
 * Schlüssel, signiert mit ihrem Ed25519-Schlüssel (der Identität).
 *
 * Entsteht nur über [pruefen] (fremdes Bündel) oder [erzeugen] (eigenes).
 */
class Personenbuendel private constructor(
    val kontoId: String,
    val version: Long,
    val schluessel: OeffentlicherPersonenschluessel,
    /** Öffentliches X-Wing-Keyset, wie es im Bündel steht; null = keins (Frage 5, E-B3-1). */
    internal val verpackenXwing: ByteArray?,
    /** Das Bündel, wie es auf dem Server liegt; zum Ablegen bei den Kontakten. */
    val signiert: Buendel,
) {
    val fingerabdruck: Fingerabdruck get() = schluessel.identitaet

    /** Ob die Person einen X-Wing-Schlüssel anbietet. */
    val kannXwing: Boolean get() = verpackenXwing != null

    /**
     * Prüft, ob dieses Bündel ein erlaubter Nachfolger von [bekannt] ist.
     *
     * KRITISCH: Der Server kann ein älteres Bündel ausliefern (die Signatur
     * stimmt ja). Darum nie eine kleinere Version, bei gleicher Version nur
     * dieselben Bytes, und ein verschwundener X-Wing-Schlüssel ist eine
     * Herabstufung, die erst mit der Zustimmung dieser Person gilt (E-B3e-7).
     *
     * @param ohneXwing die Person hat zugestimmt, dass neue Freigaben nur klassisch sind.
     * @throws BuendelRueckschritt wenn nicht.
     * @throws KontaktOhneXwing wenn der X-Wing-Schlüssel fehlt und [ohneXwing] nicht gesetzt ist.
     */
    fun pruefeNachfolgerVon(bekannt: Personenbuendel, ohneXwing: Boolean) {
        require(bekannt.kontoId == kontoId && bekannt.fingerabdruck == fingerabdruck) {
            "Bündel verschiedener Personen verglichen"
        }
        if (version < bekannt.version) {
            throw BuendelRueckschritt("Version $version ist älter als die bekannte ${bekannt.version}")
        }
        if (version == bekannt.version && signiert.inhalt != bekannt.signiert.inhalt) {
            throw BuendelRueckschritt("Version $version mit anderem Inhalt als bekannt")
        }
        if (bekannt.kannXwing && !kannXwing && !ohneXwing) throw KontaktOhneXwing(kontoId, version)
    }

    companion object {
        /** Wie der Server (dienst/personen.go): größere Bündel nimmt er nicht an. */
        const val MAX_INHALT = 4 shl 10
        const val MAX_SIGNATUR = 256

        /**
         * Baut das eigene Bündel. Den öffentlichen X-Wing-Schlüssel
         * ([verpackenXwing]) erzeugt die App ab Android 17 (B3b-2); ohne ihn ist
         * `verpacken_xwing` leer.
         */
        fun erzeugen(
            person: Personenschluessel,
            kontoId: String,
            version: Long,
            verpackenXwing: ByteArray? = null,
        ): Personenbuendel {
            require(version >= 1) { "Version $version, erlaubt ab 1" }
            val builder = BuendelInhalt.newBuilder()
                .setKontoId(kontoId)
                .setVersion(version)
                .setPruefen(ByteString.copyFrom(person.oeffentlich.pruefenBytes()))
                .setVerpackenKlassisch(ByteString.copyFrom(person.oeffentlich.verpackenBytes()))
            verpackenXwing?.let { builder.setVerpackenXwing(ByteString.copyFrom(it)) }
            val inhalt = builder.build().toByteString()
            val buendel = Buendel.newBuilder()
                .setInhalt(inhalt)
                .setSignatur(ByteString.copyFrom(person.signieren(Signaturzweck.PERSONENBUENDEL, inhalt.toByteArray())))
                .build()
            return pruefen(buendel, kontoId, person.oeffentlich.identitaet)
        }

        /**
         * Prüft ein Bündel vom Server gegen das, was wir von der Person wissen:
         * ihre Konto-ID und ihren Fingerabdruck (aus dem QR-Code).
         *
         * KRITISCH: Gilt nur, wenn alles passt: Konto-ID, Fingerabdruck über den
         * Prüfschlüssel im Bündel und die Signatur mit genau diesem Schlüssel.
         * Sonst könnte der Server einer Person fremde Schlüssel unterschieben.
         *
         * @throws BuendelUngueltig wenn etwas nicht passt.
         */
        fun pruefen(buendel: Buendel, kontoId: String, fingerabdruck: Fingerabdruck): Personenbuendel {
            if (buendel.inhalt.size() > MAX_INHALT) throw BuendelUngueltig("Inhalt zu groß")
            if (buendel.signatur.size() > MAX_SIGNATUR) throw BuendelUngueltig("Signatur zu groß")
            val inhalt = try {
                BuendelInhalt.parseFrom(buendel.inhalt)
            } catch (e: InvalidProtocolBufferException) {
                throw BuendelUngueltig("Inhalt ist kein BuendelInhalt", e)
            }
            if (inhalt.kontoId != kontoId) throw BuendelUngueltig("Bündel gehört zu einem anderen Konto")
            if (inhalt.version < 1) throw BuendelUngueltig("Version ${inhalt.version}, erlaubt ab 1")
            val schluessel = OeffentlicherPersonenschluessel.ausBytes(
                pruefen = inhalt.pruefen.toByteArray(),
                verpacken = inhalt.verpackenKlassisch.toByteArray(),
            )
            if (schluessel.identitaet != fingerabdruck) throw BuendelUngueltig("Fingerabdruck passt nicht")
            if (!schluessel.pruefen(Signaturzweck.PERSONENBUENDEL, buendel.inhalt.toByteArray(), buendel.signatur.toByteArray())) {
                throw BuendelUngueltig("Signatur ungültig")
            }
            return Personenbuendel(
                kontoId = kontoId,
                version = inhalt.version,
                schluessel = schluessel,
                verpackenXwing = inhalt.verpackenXwing.takeUnless { it.isEmpty }?.toByteArray(),
                signiert = buendel,
            )
        }

        /**
         * Liest nur die Version, ohne zu prüfen: um die nächste Version des
         * eigenen Bündels zu wählen, auch wenn das alte kaputt ist (der Server
         * lehnt eine zu kleine dann ab, mehr nicht).
         */
        internal fun versionUngeprueft(buendel: Buendel): Long = try {
            BuendelInhalt.parseFrom(buendel.inhalt).version
        } catch (_: InvalidProtocolBufferException) {
            0
        }
    }
}
