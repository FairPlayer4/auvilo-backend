package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.schnittstelle.v1.Umschlag
import com.avlreminder.schnittstelle.v1.UmschlagInhalt
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import java.security.GeneralSecurityException

/** Ein Umschlag ist nicht gültig: falsch signiert, für jemand anderen oder kaputt (E-B3-4). */
open class UmschlagUngueltig(grund: String, ursache: Throwable? = null) : Exception(grund, ursache)

/**
 * Der Umschlag ist echt, aber mit X-Wing verpackt, und dieses Gerät kann das nicht
 * (E-B3e-7), meist ein älteres Handy an Stelle des bisherigen. Der Server ist
 * daran nicht schuld; die Person muss neu teilen lassen.
 */
class GeraetOhneXwing : UmschlagUngueltig("X-Wing gibt es auf diesem Gerät nicht")

/**
 * X-Wing (HPKE mit ML-KEM-768 und X25519) kommt von der Plattform: Tink bietet
 * es nur auf Android ab 17 an, auf der JVM gar nicht (Frage 5). Die App setzt
 * es um (B3b-2); in den JVM-Tests steht ein anderes HPKE-Verfahren dafür.
 */
interface XwingVerfahren {
    /** Das eigene öffentliche X-Wing-Keyset, wie es ins Bündel kommt (`verpacken_xwing`). */
    val oeffentlich: ByteArray

    /**
     * Verpackt [klartext] für das öffentliche X-Wing-Keyset [oeffentlich] aus einem
     * Bündel, gebunden an [info].
     *
     * @throws GeneralSecurityException wenn [oeffentlich] kein X-Wing-Keyset ist.
     */
    fun verpacken(oeffentlich: ByteArray, klartext: ByteArray, info: ByteArray): ByteArray

    /**
     * Entpackt mit dem eigenen privaten X-Wing-Schlüssel.
     *
     * @throws GeneralSecurityException bei falschem Schlüssel, falscher [info] oder
     *   veränderten Bytes.
     */
    fun entpacken(chiffrat: ByteArray, info: ByteArray): ByteArray
}

/** Ein geprüfter und entpackter Umschlag. */
class EntpackterUmschlag(
    val schluessel: SymmetrischerSchluessel,
    val version: Int,
    val stufe: Stufe,
    /** Konto-ID des Mitglieds, das ihn verpackt und signiert hat. */
    val absender: String,
)

/**
 * Umschläge (E-B3-4, formate.md „Umschlag“): der Freigabe-Schlüssel für ein
 * Mitglied, mit HPKE für dessen Bündel verpackt und vom Absender signiert.
 */
object Umschlaege {
    /** Wie der Server (dienst/teilen.go): größere Umschläge nimmt er nicht an. */
    const val MAX_INHALT = 4 shl 10

    /**
     * Kontext-Info von HPKE. KRITISCH: bindet an Freigabe, Version und Empfänger
     * (Review A4). Sonst ließe sich ein Umschlag für Anna aus Freigabe 1 als
     * Umschlag von Freigabe 2 ausgeben; Anna arbeitete dann mit einem Schlüssel,
     * den jemand anderes kennt.
     */
    internal fun info(freigabeId: String, version: Int, empfaenger: String): ByteArray =
        "${Zweck.UMSCHLAG}$freigabeId\n$version\n$empfaenger".toByteArray()

    /**
     * Verpackt [schluessel] (Version [version] der Freigabe [freigabeId]) für
     * [empfaenger] und signiert den Umschlag als [absenderKonto].
     *
     * @param xwing nötig für [Stufe.STUFE_XWING].
     * @throws IllegalArgumentException wenn der Empfänger diese Stufe nicht kann.
     */
    fun verpacken(
        schluessel: SymmetrischerSchluessel,
        freigabeId: String,
        version: Int,
        empfaenger: Personenbuendel,
        stufe: Stufe,
        absender: Personenschluessel,
        absenderKonto: String,
        xwing: XwingVerfahren?,
    ): Umschlag {
        val info = info(freigabeId, version, empfaenger.kontoId)
        val chiffrat = when (stufe) {
            Stufe.STUFE_KLASSISCH -> empfaenger.schluessel.verpacken(schluessel, info)
            Stufe.STUFE_XWING -> {
                val oeffentlich = requireNotNull(empfaenger.verpackenXwing) { "Empfänger hat keinen X-Wing-Schlüssel" }
                requireNotNull(xwing) { "X-Wing gibt es auf diesem Gerät nicht" }
                    .verpacken(oeffentlich, schluessel.geheimeBytes(), info)
            }
            else -> throw IllegalArgumentException("Stufe $stufe")
        }
        val inhalt = UmschlagInhalt.newBuilder()
            .setFreigabeId(freigabeId)
            .setSchluesselVersion(version)
            .setEmpfaenger(empfaenger.kontoId)
            .setAbsender(absenderKonto)
            .setStufe(stufe)
            .setChiffrat(ByteString.copyFrom(chiffrat))
            .build()
            .toByteString()
        return Umschlag.newBuilder()
            .setInhalt(inhalt)
            .setSignatur(ByteString.copyFrom(absender.signieren(Signaturzweck.UMSCHLAGINHALT, inhalt.toByteArray())))
            .build()
    }

    /**
     * Prüft und entpackt einen Umschlag für das eigene Konto [eigenesKonto].
     *
     * KRITISCH: Gilt nur, wenn er zu [freigabeId] und an [eigenesKonto] geht, vom
     * genannten Absender mit dessen Bündel signiert ist und sich mit dem eigenen
     * Schlüssel der genannten Stufe entpacken lässt. Ob der Absender Mitglied ist
     * und die Stufe erlaubt, prüft [Freigabeverwaltung.pruefeUmschlag].
     *
     * @param buendelVon das geprüfte Bündel eines Kontos (aus den Kontakten oder
     *   das eigene), null = unbekannt.
     * @throws UmschlagUngueltig wenn etwas nicht passt.
     * @throws GeraetOhneXwing wenn nur X-Wing auf diesem Gerät fehlt; Absender und
     *   Signatur sind dann schon geprüft.
     */
    fun entpacken(
        umschlag: Umschlag,
        freigabeId: String,
        eigenesKonto: String,
        eigener: Personenschluessel,
        buendelVon: (String) -> Personenbuendel?,
        xwing: XwingVerfahren?,
    ): EntpackterUmschlag {
        val inhalt = lesen(umschlag)
        if (inhalt.freigabeId != freigabeId) throw UmschlagUngueltig("Umschlag gehört zu einer anderen Freigabe")
        if (inhalt.empfaenger != eigenesKonto) throw UmschlagUngueltig("Umschlag ist für ein anderes Konto")
        if (inhalt.schluesselVersion < 1) throw UmschlagUngueltig("Version ${inhalt.schluesselVersion}, erlaubt ab 1")
        val absender = buendelVon(inhalt.absender) ?: throw UmschlagUngueltig("Absender ${inhalt.absender} unbekannt")
        if (!absender.schluessel.pruefen(Signaturzweck.UMSCHLAGINHALT, umschlag.inhalt.toByteArray(), umschlag.signatur.toByteArray())) {
            throw UmschlagUngueltig("Signatur ungültig")
        }
        val info = info(freigabeId, inhalt.schluesselVersion, eigenesKonto)
        val chiffrat = inhalt.chiffrat.toByteArray()
        val schluessel = try {
            when (inhalt.stufe) {
                Stufe.STUFE_KLASSISCH -> eigener.entpacken(chiffrat, info)
                Stufe.STUFE_XWING -> {
                    val x = xwing ?: throw GeraetOhneXwing()
                    SymmetrischerSchluessel.ausGeheimenBytes(x.entpacken(chiffrat, info))
                }
                else -> throw UmschlagUngueltig("Stufe ${inhalt.stufe} unbekannt")
            }
        } catch (e: EntschluesselnFehlgeschlagen) {
            throw UmschlagUngueltig("Umschlag lässt sich nicht entpacken", e)
        } catch (e: GeneralSecurityException) {
            throw UmschlagUngueltig("Umschlag lässt sich nicht entpacken", e)
        }
        return EntpackterUmschlag(schluessel, inhalt.schluesselVersion, inhalt.stufe, inhalt.absender)
    }

    /** Liest den Inhalt ohne Signatur zu prüfen (z. B. die Stufe zum Auswählen). */
    internal fun lesen(umschlag: Umschlag): UmschlagInhalt {
        if (umschlag.inhalt.size() > MAX_INHALT) throw UmschlagUngueltig("Inhalt zu groß")
        if (umschlag.signatur.size() > Personenbuendel.MAX_SIGNATUR) throw UmschlagUngueltig("Signatur zu groß")
        return try {
            UmschlagInhalt.parseFrom(umschlag.inhalt)
        } catch (e: InvalidProtocolBufferException) {
            throw UmschlagUngueltig("Inhalt ist kein UmschlagInhalt", e)
        }
    }
}
