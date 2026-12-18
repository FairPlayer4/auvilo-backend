package com.avlreminder.protokoll

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkeParameters

/**
 * Steht in JVM-Tests für X-Wing, das Tink nur auf Android ab 17 anbietet: HPKE
 * mit P-256, also ein anderes Verfahren als der klassische Umschlag (X25519).
 * So fällt auf, wenn ein Umschlag mit der falschen Stufe verpackt oder geöffnet
 * wird. Das echte X-Wing prüfen der Emulator-Job und die Go-Testvektoren (B3b-2).
 */
internal class ErsatzXwing : XwingVerfahren {
    private val privat = KeysetHandle.generateNew(PARAMETER, Tink.konfiguration)

    /** Öffentliches Keyset, wie es ins Bündel kommt (`verpacken_xwing`). */
    val oeffentlich: ByteArray =
        TinkProtoKeysetFormat.serializeKeysetWithoutSecret(privat.publicKeysetHandle, Tink.konfiguration)

    override fun verpacken(oeffentlich: ByteArray, klartext: ByteArray, info: ByteArray): ByteArray =
        TinkProtoKeysetFormat.parseKeysetWithoutSecret(oeffentlich, Tink.konfiguration)
            .getPrimitive(Tink.konfiguration, HybridEncrypt::class.java)
            .encrypt(klartext, info)

    override fun entpacken(chiffrat: ByteArray, info: ByteArray): ByteArray =
        privat.getPrimitive(Tink.konfiguration, HybridDecrypt::class.java).decrypt(chiffrat, info)

    private companion object {
        val PARAMETER: HpkeParameters = HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_P256_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
            .setVariant(HpkeParameters.Variant.TINK)
            .build()
    }
}

/** Eine Person mit Schlüssel, Konto und Bündel; [xwing] = null für ältere Geräte. */
internal class Testperson(val konto: String, mitXwing: Boolean) {
    val schluessel = Personenschluessel.erzeugen()
    val xwing = if (mitXwing) ErsatzXwing() else null
    val buendel = Personenbuendel.erzeugen(schluessel, konto, 1, xwing?.oeffentlich)
}
