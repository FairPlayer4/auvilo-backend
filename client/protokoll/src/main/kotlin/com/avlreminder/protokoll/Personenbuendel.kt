package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelInhalt
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException

/** Ein Bündel vom Server ist nicht das, was es sein soll (E-B3-1). */
class BuendelUngueltig(grund: String, ursache: Throwable? = null) : Exception(grund, ursache)

/**
 * Ein neues Bündel passt nicht zu dem, das wir von dieser Person schon kennen:
 * ältere Version, andere Bytes bei gleicher Version oder ohne X-Wing (E-B3-1).
 */
class BuendelRueckschritt(grund: String) : Exception(grund)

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
    /** Ob die Person einen X-Wing-Schlüssel anbietet (Frage 5, E-B3-1). */
    val kannXwing: Boolean,
    /** Das Bündel, wie es auf dem Server liegt; zum Ablegen bei den Kontakten. */
    val signiert: Buendel,
) {
    val fingerabdruck: Fingerabdruck get() = schluessel.identitaet

    /**
     * Prüft, ob dieses Bündel ein erlaubter Nachfolger von [bekannt] ist.
     *
     * KRITISCH: Der Server kann ein älteres Bündel ausliefern (die Signatur
     * stimmt ja). Darum nie eine kleinere Version, bei gleicher Version nur
     * dieselben Bytes, und ein verschwundener X-Wing-Schlüssel ist eine
     * Herabstufung, die erst mit der Zustimmung aus E-B3-5 gilt (B3b).
     *
     * @throws BuendelRueckschritt wenn nicht.
     */
    fun pruefeNachfolgerVon(bekannt: Personenbuendel) {
        require(bekannt.kontoId == kontoId && bekannt.fingerabdruck == fingerabdruck) {
            "Bündel verschiedener Personen verglichen"
        }
        if (version < bekannt.version) {
            throw BuendelRueckschritt("Version $version ist älter als die bekannte ${bekannt.version}")
        }
        if (version == bekannt.version && signiert.inhalt != bekannt.signiert.inhalt) {
            throw BuendelRueckschritt("Version $version mit anderem Inhalt als bekannt")
        }
        if (bekannt.kannXwing && !kannXwing) {
            throw BuendelRueckschritt("X-Wing-Schlüssel fehlt in Version $version (Herabstufung)")
        }
    }

    companion object {
        /** Wie der Server (dienst/personen.go): größere Bündel nimmt er nicht an. */
        const val MAX_INHALT = 4 shl 10
        const val MAX_SIGNATUR = 256

        /**
         * Baut das eigene Bündel. X-Wing kommt mit B3b (Adapter in der App),
         * bis dahin ist `verpacken_xwing` leer.
         */
        fun erzeugen(person: Personenschluessel, kontoId: String, version: Long): Personenbuendel {
            require(version >= 1) { "Version $version, erlaubt ab 1" }
            val inhalt = BuendelInhalt.newBuilder()
                .setKontoId(kontoId)
                .setVersion(version)
                .setPruefen(ByteString.copyFrom(person.oeffentlich.pruefenBytes()))
                .setVerpackenKlassisch(ByteString.copyFrom(person.oeffentlich.verpackenBytes()))
                .build()
                .toByteString()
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
                kannXwing = !inhalt.verpackenXwing.isEmpty,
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
