package com.avlreminder.protokoll

import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelInhalt
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.signature.Ed25519PublicKey
import com.google.protobuf.ByteString

/** Hilfen, um in Tests Bündel auch gezielt falsch zu bauen. */
internal object TinkHilfe {
    fun ed25519Roh(pruefen: ByteArray): ByteArray {
        val k = TinkProtoKeysetFormat.parseKeysetWithoutSecret(pruefen, Tink.konfiguration)
        return (k.getAt(0).key as Ed25519PublicKey).publicKeyBytes.toByteArray()
    }

    /** Öffentliches Keyset mit den Schlüsseln aus [erster] und [zweiter]; [zweiter] ist primär. */
    fun zweiSchluessel(erster: ByteArray, zweiter: ByteArray): ByteArray {
        val a = TinkProtoKeysetFormat.parseKeysetWithoutSecret(erster, Tink.konfiguration).getAt(0)
        val b = TinkProtoKeysetFormat.parseKeysetWithoutSecret(zweiter, Tink.konfiguration).getAt(0)
        val beide = KeysetHandle.newBuilder()
            .addEntry(KeysetHandle.importKey(a.key).withFixedId(a.id))
            .addEntry(KeysetHandle.importKey(b.key).withFixedId(b.id).makePrimary())
            .build()
        return TinkProtoKeysetFormat.serializeKeysetWithoutSecret(beide, Tink.konfiguration)
    }

    /** Inhalt eines gültigen Bündels von [person], zum Abwandeln. */
    fun inhalt(person: Personenschluessel, kontoId: String, version: Long = 1): BuendelInhalt.Builder =
        BuendelInhalt.newBuilder()
            .setKontoId(kontoId)
            .setVersion(version)
            .setPruefen(ByteString.copyFrom(person.oeffentlich.pruefenBytes()))
            .setVerpackenKlassisch(ByteString.copyFrom(person.oeffentlich.verpackenBytes()))

    /** Signiert [inhalt] mit [signierer] für [zweck]. */
    fun buendel(
        inhalt: ByteArray,
        signierer: Personenschluessel,
        zweck: Signaturzweck = Signaturzweck.PERSONENBUENDEL,
    ): Buendel = Buendel.newBuilder()
        .setInhalt(ByteString.copyFrom(inhalt))
        .setSignatur(ByteString.copyFrom(signierer.signieren(zweck, inhalt)))
        .build()

    fun buendel(inhalt: BuendelInhalt.Builder, signierer: Personenschluessel): Buendel =
        buendel(inhalt.build().toByteArray(), signierer)
}

internal const val KONTO_ANNA = "0123456789abcdef0123456789abcdef"
internal const val KONTO_BEN = "fedcba9876543210fedcba9876543210"
internal const val KONTO_CARL = "c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0"
internal const val FREIGABE = "f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0"

/**
 * Kontext-Info des alten Umschlags v1 (ohne Bindung): nur noch für den festen
 * Testvektor in inhalt.json, der damit erzeugt wurde (formate.md, „Umschlag“).
 */
internal val UMSCHLAG_V1_INFO = "avlreminder/umschlag/v1\n".toByteArray()
