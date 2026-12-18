package com.avlreminder.verbindung

import com.avlreminder.protokoll.BuendelVersionVeraltet
import com.avlreminder.protokoll.GeraeteLogServer
import com.avlreminder.protokoll.LogNummerVergeben
import com.avlreminder.protokoll.PersonenServer
import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelHolenRequest
import com.avlreminder.schnittstelle.v1.BuendelVeroeffentlichenRequest
import com.avlreminder.schnittstelle.v1.GeraeteLogAnhaengenRequest
import com.avlreminder.schnittstelle.v1.GeraeteLogEintrag
import com.avlreminder.schnittstelle.v1.GeraeteLogHolenRequest
import com.connectrpc.Code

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
