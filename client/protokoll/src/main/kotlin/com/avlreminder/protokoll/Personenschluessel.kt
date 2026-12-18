package com.avlreminder.protokoll

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.PublicKeySign
import com.google.crypto.tink.PublicKeyVerify
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.signature.Ed25519PublicKey
import com.google.crypto.tink.signature.PredefinedSignatureParameters
import java.security.GeneralSecurityException

/**
 * Personenschlüssel (Kap. 4.1): Liegt auf allen eigenen Geräten und besteht aus
 * zwei Schlüsselpaaren, weil Tink Verschlüsseln und Signieren trennt:
 *  - **Entpacken** (HPKE mit X25519): Andere verpacken Freigabe-Schlüssel für
 *    mich; nur ich kann sie entpacken.
 *  - **Signieren** (Ed25519): Ich unterschreibe Operationen und Kontaktkarten.
 */
class Personenschluessel private constructor(
    private val entpacken: KeysetHandle,
    private val signieren: KeysetHandle,
) {
    /** Der öffentliche Teil, den andere bekommen (später per QR-Kontakt, B3). */
    val oeffentlich: OeffentlicherPersonenschluessel by lazy {
        OeffentlicherPersonenschluessel(entpacken.publicKeysetHandle, signieren.publicKeysetHandle)
    }

    /** Signiert [daten] für [zweck]. Prüfen kann jeder mit [oeffentlich]. */
    fun signieren(zweck: Signaturzweck, daten: ByteArray): ByteArray =
        signieren.getPrimitive(Tink.konfiguration, PublicKeySign::class.java)
            .sign(zweck.praefix.toByteArray() + daten)

    /**
     * Entpackt einen Schlüssel, den jemand mit [OeffentlicherPersonenschluessel.verpacken]
     * und derselben [info] für diese Person verpackt hat (klassisch, X25519).
     *
     * KRITISCH: Gelingt nur mit dem passenden privaten Schlüssel, unveränderten Bytes
     * und derselben [info] (Freigabe, Version, Empfänger, [Umschlaege.info]).
     * Sonst [EntschluesselnFehlgeschlagen], auch für einen echten Umschlag ohne Schlüssel
     * darin: HPKE prüft den Absender nicht, bauen kann ihn jeder mit [oeffentlich].
     */
    fun entpacken(umschlag: ByteArray, info: ByteArray): SymmetrischerSchluessel = try {
        val bytes = entpacken.getPrimitive(Tink.konfiguration, HybridDecrypt::class.java)
            .decrypt(umschlag, info)
        SymmetrischerSchluessel.ausGeheimenBytes(bytes)
    } catch (e: GeneralSecurityException) {
        throw EntschluesselnFehlgeschlagen("Umschlag lässt sich nicht entpacken", e)
    }

    internal fun geheimeBytesEntpacken(): ByteArray =
        TinkProtoKeysetFormat.serializeKeyset(entpacken, InsecureSecretKeyAccess.get(), Tink.konfiguration)

    internal fun geheimeBytesSignieren(): ByteArray =
        TinkProtoKeysetFormat.serializeKeyset(signieren, InsecureSecretKeyAccess.get(), Tink.konfiguration)

    override fun toString() = "Personenschluessel(${oeffentlich.fingerabdruck()})"

    companion object {
        // HPKE (RFC 9180) mit X25519 und ChaCha20-Poly1305, wie Kap. 4.1. TINK =
        // mit Schlüssel-ID vorn im Chiffrat, damit später mehrere Versionen gehen.
        internal val HPKE: HpkeParameters = HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.CHACHA20_POLY1305)
            .setVariant(HpkeParameters.Variant.TINK)
            .build()

        fun erzeugen(): Personenschluessel {
            return Personenschluessel(
                KeysetHandle.generateNew(HPKE, Tink.konfiguration),
                KeysetHandle.generateNew(PredefinedSignatureParameters.ED25519, Tink.konfiguration),
            )
        }

        internal fun ausGeheimenBytes(entpacken: ByteArray, signieren: ByteArray): Personenschluessel {
            return Personenschluessel(
                TinkProtoKeysetFormat.parseKeyset(entpacken, InsecureSecretKeyAccess.get(), Tink.konfiguration),
                TinkProtoKeysetFormat.parseKeyset(signieren, InsecureSecretKeyAccess.get(), Tink.konfiguration),
            )
        }
    }
}

/**
 * Öffentlicher Teil eines Personenschlüssels: verpacken für diese Person, ihre Signaturen prüfen.
 *
 * KRITISCH: Jedes Keyset enthält genau einen Schlüssel der erwarteten Art. Bei einem
 * Bündel vom Server prüft das [Personenbuendel.pruefen] mit [ausBytes]; sonst
 * könnte ein Keyset neben dem echten Schlüssel einen fremden enthalten, der
 * Fingerabdruck stimmte (er geht über den echten), und die Signatur des fremden
 * Schlüssels gälte trotzdem.
 */
class OeffentlicherPersonenschluessel internal constructor(
    private val verpacken: KeysetHandle,
    private val pruefen: KeysetHandle,
) {
    /**
     * Die Identität der Person (E-B3-1): Fingerabdruck nur über den
     * Ed25519-Schlüssel. Kommt später ein Schlüssel zum Verpacken dazu (X-Wing),
     * bleibt er gleich.
     */
    val identitaet: Fingerabdruck by lazy { Fingerabdruck.aus(ed25519(pruefen)) }

    /** Öffentliches Keyset zum Prüfen, wie es im Bündel steht. */
    internal fun pruefenBytes(): ByteArray =
        TinkProtoKeysetFormat.serializeKeysetWithoutSecret(pruefen, Tink.konfiguration)

    /** Öffentliches Keyset zum Verpacken (X25519), wie es im Bündel steht. */
    internal fun verpackenBytes(): ByteArray =
        TinkProtoKeysetFormat.serializeKeysetWithoutSecret(verpacken, Tink.konfiguration)

    /**
     * Verpackt [schluessel] so, dass nur diese Person ihn entpacken kann, und nur
     * mit derselben [info] (klassisch, X25519).
     */
    fun verpacken(schluessel: SymmetrischerSchluessel, info: ByteArray): ByteArray =
        verpacken.getPrimitive(Tink.konfiguration, HybridEncrypt::class.java)
            .encrypt(schluessel.geheimeBytes(), info)

    /**
     * KRITISCH: true nur, wenn [signatur] mit dem privaten Gegenstück für genau
     * diesen [zweck] und genau diese [daten] erstellt wurde.
     */
    fun pruefen(zweck: Signaturzweck, daten: ByteArray, signatur: ByteArray): Boolean =
        try {
            pruefen.getPrimitive(Tink.konfiguration, PublicKeyVerify::class.java)
                .verify(signatur, zweck.praefix.toByteArray() + daten)
            true
        } catch (_: GeneralSecurityException) {
            false
        }

    /**
     * Fingerabdruck zum Vergleichen beim Kontakt als Text, Base32 in
     * Vierergruppen ([identitaet]).
     */
    fun fingerabdruck(): String = identitaet.text

    companion object {
        /**
         * Liest die öffentlichen Keysets aus einem Bündel.
         *
         * @throws BuendelUngueltig wenn ein Keyset nicht genau einen Schlüssel der
         *   erwarteten Art und mit den erwarteten Parametern enthält.
         */
        internal fun ausBytes(pruefen: ByteArray, verpacken: ByteArray): OeffentlicherPersonenschluessel {
            val p = keyset(pruefen, "pruefen")
            val v = keyset(verpacken, "verpacken")
            ed25519(p)
            val hpke = v.getAt(0).key as? HpkePublicKey ?: throw BuendelUngueltig("verpacken ist kein HPKE-Schlüssel")
            if (hpke.parameters != Personenschluessel.HPKE) throw BuendelUngueltig("verpacken hat andere HPKE-Parameter")
            return OeffentlicherPersonenschluessel(v, p)
        }

        private fun keyset(bytes: ByteArray, name: String): KeysetHandle {
            val k = try {
                TinkProtoKeysetFormat.parseKeysetWithoutSecret(bytes, Tink.konfiguration)
            } catch (e: GeneralSecurityException) {
                throw BuendelUngueltig("$name ist kein öffentliches Keyset", e)
            }
            if (k.size() != 1) throw BuendelUngueltig("$name enthält ${k.size()} Schlüssel statt einem")
            return k
        }

        /** Der rohe Ed25519-Schlüssel (32 Bytes) des einzigen Schlüssels im Keyset. */
        private fun ed25519(k: KeysetHandle): ByteArray {
            if (k.size() != 1) throw BuendelUngueltig("pruefen enthält ${k.size()} Schlüssel statt einem")
            val schluessel = k.getAt(0).key as? Ed25519PublicKey ?: throw BuendelUngueltig("pruefen ist kein Ed25519-Schlüssel")
            return schluessel.publicKeyBytes.toByteArray()
        }
    }
}
