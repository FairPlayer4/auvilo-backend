package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.protokoll.inhalt.v1.SignierteOperation
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import java.security.MessageDigest

/** Eine Operation ist nicht gültig: kaputt, falsch signiert oder vertauscht (E-B3-6). */
class OperationUngueltig(grund: String, ursache: Throwable? = null) : Exception(grund, ursache)

/** Eine Operation, wie sie im Log des Servers steht (freigaben.proto, GespeicherteOperation). */
class ServerOperation(val nummer: Long, val operationId: String, val absender: String, val chiffrat: ByteArray)

/** Eine geprüfte und entschlüsselte Operation. */
class GeleseneOperation(
    /** Reihenfolge im Log des Servers. */
    val nummer: Long,
    val inhalt: OperationInhalt,
    /** SHA-256 über die signierten Bytes von [inhalt]; der Nachfolger nennt ihn als Vorgänger. */
    val hash: ByteArray,
) {
    val absender: String get() = inhalt.absender
    val operationId: String get() = inhalt.operationId
}

/**
 * Operationen einer Freigabe (E-B3-6, formate.md „Operation“): erst signiert,
 * dann mit dem Freigabe-Schlüssel verschlüsselt. Der Server sieht nur Chiffrat,
 * `operation_id` und das Konto der Sitzung.
 */
object Operationen {
    /** Wie der Server (dienst/teilen.go): größere Operationen nimmt er nicht an. */
    const val MAX_CHIFFRAT = 16 shl 10

    /**
     * Associated Data. KRITISCH: bindet an Freigabe und Schlüsselversion, damit
     * der Server keine Operation aus einer anderen Freigabe unterschieben kann.
     */
    internal fun zugehoerig(freigabeId: String, version: Int): ByteArray =
        "${Zweck.OPERATION_CHIFFRAT}$freigabeId\n$version".toByteArray()

    /**
     * Signiert [inhalt] mit dem Personenschlüssel und verschlüsselt das Ergebnis
     * mit [schluessel]. Freigabe und Version stehen in [inhalt].
     */
    fun versiegeln(inhalt: OperationInhalt, absender: Personenschluessel, schluessel: SymmetrischerSchluessel): ByteArray {
        val bytes = inhalt.toByteArray()
        val signiert = SignierteOperation.newBuilder()
            .setInhalt(ByteString.copyFrom(bytes))
            .setSignatur(ByteString.copyFrom(absender.signieren(Signaturzweck.OPERATION, bytes)))
            .build()
        val chiffrat = schluessel.verschluesseln(signiert.toByteArray(), zugehoerig(inhalt.freigabeId, inhalt.schluesselVersion))
        require(chiffrat.size <= MAX_CHIFFRAT) { "Operation zu groß (${chiffrat.size} Bytes)" }
        return chiffrat
    }

    /**
     * Entschlüsselt und prüft eine Operation aus dem Log.
     *
     * KRITISCH: Gilt nur, wenn alles zusammenpasst: entschlüsselbar mit dem
     * Schlüssel dieser Freigabe und Version, Freigabe, `operation_id` und
     * Absender wie beim Server, signiert mit dem Bündel des Absenders. Sonst
     * könnte ein Mitglied im Namen eines anderen schreiben, oder der Server
     * Operationen zwischen Freigaben vertauschen. Ob der Absender Mitglied ist,
     * prüft [Freigabeverwaltung].
     *
     * @throws OperationUngueltig wenn etwas nicht passt.
     */
    fun oeffnen(
        op: ServerOperation,
        freigabeId: String,
        version: Int,
        schluessel: SymmetrischerSchluessel,
        buendelVon: (String) -> Personenbuendel?,
    ): GeleseneOperation {
        val klartext = try {
            schluessel.entschluesseln(op.chiffrat, zugehoerig(freigabeId, version))
        } catch (e: EntschluesselnFehlgeschlagen) {
            throw OperationUngueltig("Operation ${op.nummer} lässt sich nicht entschlüsseln", e)
        }
        val (signiert, inhalt) = try {
            val s = SignierteOperation.parseFrom(klartext)
            s to OperationInhalt.parseFrom(s.inhalt)
        } catch (e: InvalidProtocolBufferException) {
            throw OperationUngueltig("Operation ${op.nummer} ist keine Operation", e)
        }
        when {
            inhalt.freigabeId != freigabeId -> throw OperationUngueltig("Operation ${op.nummer} gehört zu einer anderen Freigabe")
            inhalt.schluesselVersion != version -> throw OperationUngueltig("Operation ${op.nummer} nennt eine andere Version")
            inhalt.operationId != op.operationId -> throw OperationUngueltig("Operation ${op.nummer} hat eine andere ID als beim Server")
            inhalt.absender != op.absender -> throw OperationUngueltig("Operation ${op.nummer} hat einen anderen Absender als beim Server")
        }
        val buendel = buendelVon(inhalt.absender) ?: throw OperationUngueltig("Absender von Operation ${op.nummer} unbekannt")
        if (!buendel.schluessel.pruefen(Signaturzweck.OPERATION, signiert.inhalt.toByteArray(), signiert.signatur.toByteArray())) {
            throw OperationUngueltig("Signatur von Operation ${op.nummer} ungültig")
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(signiert.inhalt.toByteArray())
        return GeleseneOperation(op.nummer, inhalt, hash)
    }
}
