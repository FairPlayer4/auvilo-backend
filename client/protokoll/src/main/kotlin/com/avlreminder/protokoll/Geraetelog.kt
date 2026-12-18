package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.GeraeteLogArt
import com.avlreminder.schnittstelle.v1.GeraeteLogEintrag
import com.avlreminder.schnittstelle.v1.GeraeteLogInhalt
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import java.security.MessageDigest

/** Das Geräte-Log vom Server ist nicht gültig signiert oder nicht lückenlos (E-B3-2). */
class LogUngueltig(grund: String, ursache: Throwable? = null) : Exception(grund, ursache)

/** Der Server zeigt weniger oder eine andere Vorgeschichte als schon gesehen (E-B3-2). */
class LogRueckschritt(grund: String) : Exception(grund)

/** Die Nummer ist schon vergeben: Ein anderes Gerät hat gerade angehängt. */
class LogNummerVergeben : Exception("Ein anderes Gerät hat gerade ins Geräte-Log geschrieben")

/** Das Geräte-Log des eigenen Kontos auf dem Server (GeraeteDienst, geraete.proto). */
interface GeraeteLogServer {
    /** @throws LogNummerVergeben wenn die Nummer nicht die nächste ist. */
    suspend fun anhaengen(eintrag: GeraeteLogEintrag)

    /** Einträge ab Nummer [ab], aufsteigend, höchstens 100; leer am Ende. */
    suspend fun holen(ab: Long): List<GeraeteLogEintrag>
}

/** Ein geprüfter Eintrag. */
data class Logeintrag(val nummer: Long, val geraetId: String, val art: GeraeteLogArt, val kannXwing: Boolean)

/**
 * Bis wohin ein Gerät das Log schon gesehen hat: Nummer und Hash des letzten
 * Eintrags (hex). Das Gerät legt ihn ab und gibt ihn beim nächsten Prüfen mit.
 */
data class Logstand(val nummer: Long, val hash: String)

/** Was Server-Liste und Log unterschiedlich sehen (E-B3-2: Hinweis, nicht folgen). */
data class Abweichung(val nurServer: Set<String>, val nurLog: Set<String>) {
    val keine: Boolean get() = nurServer.isEmpty() && nurLog.isEmpty()
}

/**
 * Das signierte Geräte-Log des eigenen Kontos (E-B3-2): Jede Freischaltung und
 * Sperre eines Geräts, signiert mit dem Personenschlüssel und mit dem Hash des
 * vorigen Eintrags verkettet. Der Server hängt nur an.
 *
 * Entsteht nur über [pruefen], [holen] oder [eintragen].
 */
class Geraetelog private constructor(
    val eintraege: List<Logeintrag>,
    /** Hash des letzten Eintrags, leer beim leeren Log. */
    private val letzterHash: ByteArray,
) {
    /** Zum Ablegen für das nächste Prüfen; null beim leeren Log. */
    val stand: Logstand? get() = eintraege.lastOrNull()?.let { Logstand(it.nummer, letzterHash.hex()) }

    /** Der jeweils letzte Eintrag je Gerät. */
    fun geraete(): Map<String, Logeintrag> = eintraege.associateBy { it.geraetId }

    /** Geräte, deren letzter Eintrag eine Freischaltung ist. */
    fun freigeschaltet(): Set<String> =
        geraete().values.filter { it.art == GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET }.map { it.geraetId }.toSet()

    /** Ob alle freigeschalteten Geräte X-Wing können (E-B3-1, B3-9); false ohne Geräte. */
    fun alleKoennenXwing(): Boolean {
        val aktiv = geraete().values.filter { it.art == GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET }
        return aktiv.isNotEmpty() && aktiv.all { it.kannXwing }
    }

    /** Vergleicht mit den Geräten, die der Server als freigeschaltet führt. */
    fun abweichungen(serverFreigeschaltet: Set<String>): Abweichung {
        val log = freigeschaltet()
        return Abweichung(nurServer = serverFreigeschaltet - log, nurLog = log - serverFreigeschaltet)
    }

    companion object {
        /** Wie der Server (dienst/personen.go, speicher.MaxGeraeteLog). */
        const val MAX_INHALT = 1 shl 10
        const val MAX_SIGNATUR = 256
        const val MAX_EINTRAEGE = 1000

        /** Versuche beim Anhängen, wenn andere Geräte gleichzeitig schreiben. */
        private const val VERSUCHE = 3

        private val GERAET_ID = Regex("[0-9a-f]{32}")

        /**
         * Prüft das ganze Log ab Nummer 1.
         *
         * KRITISCH: Gilt nur lückenlos ab 1, jeder Eintrag mit dem Personenschlüssel
         * für dieses Konto signiert und mit dem Hash des vorigen verkettet. Und es
         * muss [bekannt] fortsetzen: Der Server darf weder Einträge verschweigen noch
         * die Vorgeschichte austauschen, sonst könnte er eine Sperre ungeschehen
         * machen.
         *
         * @throws LogUngueltig wenn ein Eintrag nicht passt.
         * @throws LogRueckschritt wenn das Log [bekannt] nicht fortsetzt.
         */
        fun pruefen(
            eintraege: List<GeraeteLogEintrag>,
            kontoId: String,
            person: OeffentlicherPersonenschluessel,
            bekannt: Logstand?,
        ): Geraetelog {
            if (eintraege.size > MAX_EINTRAEGE) throw LogUngueltig("mehr als $MAX_EINTRAEGE Einträge")
            val geprueft = ArrayList<Logeintrag>(eintraege.size)
            var vorgaenger = ByteArray(0)
            for ((i, e) in eintraege.withIndex()) {
                val nummer = i + 1L
                val inhalt = inhaltPruefen(e, person)
                if (inhalt.nummer != nummer) throw LogUngueltig("Eintrag $nummer trägt Nummer ${inhalt.nummer}")
                if (inhalt.kontoId != kontoId) throw LogUngueltig("Eintrag $nummer gehört zu einem anderen Konto")
                if (!MessageDigest.isEqual(inhalt.vorgaenger.toByteArray(), vorgaenger)) {
                    throw LogUngueltig("Eintrag $nummer setzt nicht den vorigen fort")
                }
                if (!GERAET_ID.matches(inhalt.geraetId)) throw LogUngueltig("Eintrag $nummer: Geräte-ID ungültig")
                if (inhalt.art != GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET && inhalt.art != GeraeteLogArt.GERAETE_LOG_ART_GESPERRT) {
                    throw LogUngueltig("Eintrag $nummer: Art ${inhalt.art}")
                }
                geprueft += Logeintrag(nummer, inhalt.geraetId, inhalt.art, inhalt.kannXwing)
                vorgaenger = sha256(e.inhalt.toByteArray())
            }
            if (bekannt != null) {
                if (bekannt.nummer > geprueft.size) {
                    throw LogRueckschritt("Log endet bei ${geprueft.size}, bekannt war ${bekannt.nummer}")
                }
                val dort = sha256(eintraege[(bekannt.nummer - 1).toInt()].inhalt.toByteArray()).hex()
                if (dort != bekannt.hash) throw LogRueckschritt("Eintrag ${bekannt.nummer} hat sich geändert")
            }
            return Geraetelog(geprueft, vorgaenger)
        }

        /** Holt das ganze Log vom Server und prüft es ([pruefen]). */
        suspend fun holen(
            server: GeraeteLogServer,
            kontoId: String,
            person: OeffentlicherPersonenschluessel,
            bekannt: Logstand?,
        ): Geraetelog {
            val alle = ArrayList<GeraeteLogEintrag>()
            while (true) {
                val seite = server.holen(alle.size + 1L)
                if (seite.isEmpty()) break
                alle += seite
                // Ein Server, der nie aufhört, soll uns nicht festhalten.
                if (alle.size > MAX_EINTRAEGE) throw LogUngueltig("mehr als $MAX_EINTRAEGE Einträge")
            }
            return pruefen(alle, kontoId, person, bekannt)
        }

        /**
         * Trägt [geraetId] mit [art] ein, falls der letzte Eintrag des Geräts nicht
         * schon genau das sagt (so darf ein Gerät beim Start immer „ich bin
         * freigeschaltet“ eintragen, E-B3-2). Schreibt ein anderes Gerät
         * gleichzeitig, liest es neu und versucht es noch einmal.
         *
         * @return das Log mit dem neuen Eintrag.
         * @throws LogNummerVergeben wenn es nach mehreren Versuchen nicht klappt.
         */
        suspend fun eintragen(
            server: GeraeteLogServer,
            kontoId: String,
            person: Personenschluessel,
            geraetId: String,
            art: GeraeteLogArt,
            kannXwing: Boolean,
            bekannt: Logstand?,
        ): Geraetelog {
            require(GERAET_ID.matches(geraetId)) { "Geräte-ID ungültig" }
            require(art == GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET || art == GeraeteLogArt.GERAETE_LOG_ART_GESPERRT) { "Art $art" }
            var stand = bekannt
            repeat(VERSUCHE) {
                val log = holen(server, kontoId, person.oeffentlich, stand)
                val letzter = log.geraete()[geraetId]
                if (letzter != null && letzter.art == art && letzter.kannXwing == kannXwing) return log
                val inhalt = GeraeteLogInhalt.newBuilder()
                    .setKontoId(kontoId)
                    .setNummer(log.eintraege.size + 1L)
                    .setVorgaenger(ByteString.copyFrom(log.letzterHash))
                    .setGeraetId(geraetId)
                    .setArt(art)
                    .setKannXwing(kannXwing)
                    .build()
                    .toByteString()
                val eintrag = GeraeteLogEintrag.newBuilder()
                    .setInhalt(inhalt)
                    .setSignatur(ByteString.copyFrom(person.signieren(Signaturzweck.GERAETELOG, inhalt.toByteArray())))
                    .build()
                try {
                    server.anhaengen(eintrag)
                    val neu = log.eintraege + Logeintrag(log.eintraege.size + 1L, geraetId, art, kannXwing)
                    return Geraetelog(neu, sha256(inhalt.toByteArray()))
                } catch (_: LogNummerVergeben) {
                    stand = log.stand
                }
            }
            throw LogNummerVergeben()
        }

        private fun inhaltPruefen(e: GeraeteLogEintrag, person: OeffentlicherPersonenschluessel): GeraeteLogInhalt {
            if (e.inhalt.size() > MAX_INHALT) throw LogUngueltig("Inhalt zu groß")
            if (e.signatur.size() > MAX_SIGNATUR) throw LogUngueltig("Signatur zu groß")
            if (!person.pruefen(Signaturzweck.GERAETELOG, e.inhalt.toByteArray(), e.signatur.toByteArray())) {
                throw LogUngueltig("Signatur ungültig")
            }
            return try {
                GeraeteLogInhalt.parseFrom(e.inhalt)
            } catch (ex: InvalidProtocolBufferException) {
                throw LogUngueltig("Inhalt ist kein GeraeteLogInhalt", ex)
            }
        }

        private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}

/** Bytes als Kleinbuchstaben-Hex (z. B. Hashes, zufällige IDs). */
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
