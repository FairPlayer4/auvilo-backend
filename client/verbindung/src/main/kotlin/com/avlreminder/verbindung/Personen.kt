package com.avlreminder.verbindung

import com.avlreminder.protokoll.BuendelVersionVeraltet
import com.avlreminder.protokoll.GeraeteLogServer
import com.avlreminder.protokoll.LogNummerVergeben
import com.avlreminder.protokoll.PersonenServer
import com.avlreminder.protokoll.XwingSchluesselServer
import com.avlreminder.protokoll.XwingSchluesselVorhanden
import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelHolenRequest
import com.avlreminder.schnittstelle.v1.BuendelVeroeffentlichenRequest
import com.avlreminder.schnittstelle.v1.GeraeteLogAnhaengenRequest
import com.avlreminder.schnittstelle.v1.GeraeteLogEintrag
import com.avlreminder.schnittstelle.v1.GeraeteLogHolenRequest
import com.avlreminder.schnittstelle.v1.XwingSchluesselAblegenRequest
import com.avlreminder.schnittstelle.v1.XwingSchluesselHolenRequest
import com.connectrpc.Code
import com.google.protobuf.ByteString

/**
 * Die Bündel der Personen auf dem Server (personen.proto, E-B3-1).
 *
 * KRITISCH: Nur not_found heißt „kein Bündel“, nur failed_precondition beim
 * Veröffentlichen „Version veraltet“; permission_denied heißt wie überall „nicht
 * freigeschaltet“ (alle Aufrufe brauchen ein freigeschaltetes Gerät). Alles andere
 * bleibt ein Serverfehler, sonst hielte ein Gerät etwa einen Netzfehler für
 * „Person hat kein Bündel“.
 */
class ServerPersonen(private val verbindung: Verbindung, private val token: suspend () -> String) : PersonenServer {
    /** Mit festem Token (Tests, kurze Abläufe). */
    constructor(verbindung: Verbindung, token: String) : this(verbindung, { token })

    override suspend fun buendelHolen(kontoId: String): Buendel? =
        try {
            val anfrage = BuendelHolenRequest.newBuilder().setKontoId(kontoId).build()
            verbindung.personen.buendelHolen(anfrage, mitSitzung(token())).ergebnis().buendel
        } catch (e: Serverfehler) {
            if (e.code == Code.NOT_FOUND && e.vomDienst) null else throw e.nichtFreigeschaltetOder()
        }

    override suspend fun buendelVeroeffentlichen(buendel: Buendel) {
        try {
            val anfrage = BuendelVeroeffentlichenRequest.newBuilder().setBuendel(buendel).build()
            verbindung.personen.buendelVeroeffentlichen(anfrage, mitSitzung(token())).ergebnis()
        } catch (e: Serverfehler) {
            if (e.code == Code.FAILED_PRECONDITION && e.vomDienst) throw BuendelVersionVeraltet()
            throw e.nichtFreigeschaltetOder()
        }
    }
}

/**
 * Das Geräte-Log des eigenen Kontos (geraete.proto, E-B3-2).
 *
 * KRITISCH: Nur failed_precondition beim Anhängen heißt „Nummer vergeben“ (ein
 * anderes Gerät war schneller); dann liest der Ablauf neu und versucht es erneut.
 * resource_exhausted (Log voll) und alles andere bleiben Serverfehler.
 */
class ServerGeraeteLog(private val verbindung: Verbindung, private val token: suspend () -> String) : GeraeteLogServer {
    /** Mit festem Token (Tests, kurze Abläufe). */
    constructor(verbindung: Verbindung, token: String) : this(verbindung, { token })

    override suspend fun anhaengen(eintrag: GeraeteLogEintrag) {
        try {
            val anfrage = GeraeteLogAnhaengenRequest.newBuilder().setEintrag(eintrag).build()
            verbindung.geraete.geraeteLogAnhaengen(anfrage, mitSitzung(token())).ergebnis()
        } catch (e: Serverfehler) {
            if (e.code == Code.FAILED_PRECONDITION && e.vomDienst) throw LogNummerVergeben()
            throw e.nichtFreigeschaltetOder()
        }
    }

    override suspend fun holen(ab: Long): List<GeraeteLogEintrag> =
        try {
            val anfrage = GeraeteLogHolenRequest.newBuilder().setAb(ab).build()
            verbindung.geraete.geraeteLogHolen(anfrage, mitSitzung(token())).ergebnis().eintraegeList
        } catch (e: Serverfehler) {
            throw e.nichtFreigeschaltetOder()
        }
}

/**
 * Der Platz für den X-Wing-Schlüssel des eigenen Kontos (schluessel.proto, Weg A in
 * docs/b3-entwurf.md).
 *
 * KRITISCH: Nur not_found vom Dienst heißt „noch keiner“ und nur already_exists
 * vom Dienst „schon einer da“. Hielte ein Gerät einen Netz- oder Proxyfehler für
 * „noch keiner“, erzeugte es einen eigenen Schlüssel; abgelegt würde der zwar
 * nicht, aber das Gerät zöge mit einem falschen Zustand weiter.
 */
class ServerXwingSchluessel(private val verbindung: Verbindung, private val token: suspend () -> String) : XwingSchluesselServer {
    /** Mit festem Token (Tests, kurze Abläufe). */
    constructor(verbindung: Verbindung, token: String) : this(verbindung, { token })

    override suspend fun holen(): ByteArray? =
        try {
            verbindung.schluessel.xwingSchluesselHolen(XwingSchluesselHolenRequest.getDefaultInstance(), mitSitzung(token()))
                .ergebnis().chiffrat.toByteArray()
        } catch (e: Serverfehler) {
            if (e.code == Code.NOT_FOUND && e.vomDienst) null else throw e.nichtFreigeschaltetOder()
        }

    override suspend fun ablegen(chiffrat: ByteArray) {
        try {
            val anfrage = XwingSchluesselAblegenRequest.newBuilder().setChiffrat(ByteString.copyFrom(chiffrat)).build()
            verbindung.schluessel.xwingSchluesselAblegen(anfrage, mitSitzung(token())).ergebnis()
        } catch (e: Serverfehler) {
            if (e.code == Code.ALREADY_EXISTS && e.vomDienst) throw XwingSchluesselVorhanden()
            throw e.nichtFreigeschaltetOder()
        }
    }
}
