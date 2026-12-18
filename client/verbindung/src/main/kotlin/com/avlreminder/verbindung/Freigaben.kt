package com.avlreminder.verbindung

import com.avlreminder.protokoll.FreigabeNichtGefunden
import com.avlreminder.protokoll.FreigabeStand
import com.avlreminder.protokoll.FreigabenGrenze
import com.avlreminder.protokoll.FreigabenServer
import com.avlreminder.protokoll.NeueOperation
import com.avlreminder.protokoll.ServerOperation
import com.avlreminder.schnittstelle.v1.FreigabeAnlegenRequest
import com.avlreminder.schnittstelle.v1.FreigabenAuflistenRequest
import com.avlreminder.schnittstelle.v1.MitgliedHinzufuegenRequest
import com.avlreminder.schnittstelle.v1.OperationAnhaengenRequest
import com.avlreminder.schnittstelle.v1.OperationenHolenRequest
import com.avlreminder.schnittstelle.v1.UmschlaegeHolenRequest
import com.avlreminder.schnittstelle.v1.UmschlagAblegenRequest
import com.avlreminder.schnittstelle.v1.Umschlag
import com.connectrpc.Code
import com.google.protobuf.ByteString
import com.avlreminder.schnittstelle.v1.NeueOperation as NeueOperationProto

/**
 * Die Freigaben auf dem Server (freigaben.proto, E-B3-4 bis E-B3-6).
 *
 * KRITISCH: Nur not_found heißt „Freigabe nicht gefunden“ (gibt es nicht oder
 * nicht Mitglied), nur resource_exhausted „Grenze erreicht“, permission_denied
 * wie überall „nicht freigeschaltet“. Alles andere bleibt ein Serverfehler;
 * sonst hielte ein Gerät etwa einen Netzfehler für „nicht mehr Mitglied“.
 */
class ServerFreigaben(private val verbindung: Verbindung, private val token: suspend () -> String) : FreigabenServer {
    /** Mit festem Token (Tests, kurze Abläufe). */
    constructor(verbindung: Verbindung, token: String) : this(verbindung, { token })

    override suspend fun anlegen(freigabeId: String, mitglieder: List<String>, umschlaege: List<Umschlag>, erste: NeueOperation) {
        aufruf(freigabeId) {
            val anfrage = FreigabeAnlegenRequest.newBuilder()
                .setFreigabeId(freigabeId)
                .addAllMitglieder(mitglieder)
                .addAllUmschlaege(umschlaege)
                .setErsteOperation(erste.proto())
                .build()
            verbindung.freigaben.freigabeAnlegen(anfrage, mitSitzung(token())).ergebnis()
        }
    }

    override suspend fun auflisten(): List<FreigabeStand> = aufruf("") {
        verbindung.freigaben.freigabenAuflisten(FreigabenAuflistenRequest.getDefaultInstance(), mitSitzung(token()))
            .ergebnis().freigabenList.map { FreigabeStand(it.freigabeId, it.mitgliederList, it.letzteNummer) }
    }

    override suspend fun mitgliedHinzufuegen(freigabeId: String, kontoId: String, umschlag: Umschlag, operation: NeueOperation): Long =
        aufruf(freigabeId) {
            val anfrage = MitgliedHinzufuegenRequest.newBuilder()
                .setFreigabeId(freigabeId)
                .setKontoId(kontoId)
                .setUmschlag(umschlag)
                .setOperation(operation.proto())
                .build()
            verbindung.freigaben.mitgliedHinzufuegen(anfrage, mitSitzung(token())).ergebnis().nummer
        }

    override suspend fun umschlagAblegen(freigabeId: String, umschlag: Umschlag) {
        aufruf(freigabeId) {
            val anfrage = UmschlagAblegenRequest.newBuilder().setFreigabeId(freigabeId).setUmschlag(umschlag).build()
            verbindung.freigaben.umschlagAblegen(anfrage, mitSitzung(token())).ergebnis()
        }
    }

    override suspend fun umschlaegeHolen(freigabeId: String): List<Umschlag> = aufruf(freigabeId) {
        val anfrage = UmschlaegeHolenRequest.newBuilder().setFreigabeId(freigabeId).build()
        verbindung.freigaben.umschlaegeHolen(anfrage, mitSitzung(token())).ergebnis().umschlaegeList
    }

    override suspend fun anhaengen(freigabeId: String, operation: NeueOperation): Long = aufruf(freigabeId) {
        val anfrage = OperationAnhaengenRequest.newBuilder().setFreigabeId(freigabeId).setOperation(operation.proto()).build()
        verbindung.freigaben.operationAnhaengen(anfrage, mitSitzung(token())).ergebnis().nummer
    }

    override suspend fun operationenHolen(freigabeId: String, ab: Long): List<ServerOperation> = aufruf(freigabeId) {
        val anfrage = OperationenHolenRequest.newBuilder().setFreigabeId(freigabeId).setAb(ab).build()
        verbindung.freigaben.operationenHolen(anfrage, mitSitzung(token())).ergebnis().operationenList
            .map { ServerOperation(it.nummer, it.operationId, it.absender, it.chiffrat.toByteArray()) }
    }

    private suspend fun <T> aufruf(freigabeId: String, block: suspend () -> T): T =
        try {
            block()
        } catch (e: Serverfehler) {
            throw when {
                e.vomDienst && e.code == Code.NOT_FOUND -> FreigabeNichtGefunden(freigabeId)
                e.vomDienst && e.code == Code.RESOURCE_EXHAUSTED -> FreigabenGrenze()
                else -> e.nichtFreigeschaltetOder()
            }
        }

    private fun NeueOperation.proto(): NeueOperationProto =
        NeueOperationProto.newBuilder().setOperationId(operationId).setChiffrat(ByteString.copyFrom(chiffrat)).build()
}
