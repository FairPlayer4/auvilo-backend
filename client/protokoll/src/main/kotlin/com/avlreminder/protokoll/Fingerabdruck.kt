package com.avlreminder.protokoll

import java.security.MessageDigest

/**
 * Fingerabdruck einer Person (E-B3-1): SHA-256 über den öffentlichen
 * Ed25519-Schlüssel (32 Bytes, mit Zweck davor), davon die ersten 16 Bytes.
 * Steht im QR-Code eines Kontakts und in der App unter „Schlüssel“ (A-15).
 *
 * 16 Bytes = 128 Bit: Ein Fremder müsste einen eigenen Schlüssel mit
 * demselben Fingerabdruck finden (zweites Urbild), das ist nicht machbar.
 */
class Fingerabdruck private constructor(private val bytes: ByteArray) {
    /** Als Text: Base32 in Vierergruppen, z. B. `ABCD-EFGH-…-XY`. */
    val text: String get() = kompakt.chunked(4).joinToString("-")

    /** Als Text ohne Bindestriche (26 Zeichen), für den QR-Code. */
    val kompakt: String get() = Base32.kodiere(bytes)

    fun bytes(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?) = other is Fingerabdruck && MessageDigest.isEqual(bytes, other.bytes)

    override fun hashCode() = bytes.contentHashCode()

    override fun toString() = text

    companion object {
        const val LAENGE = 16

        /** Fingerabdruck zum rohen Ed25519-Schlüssel. */
        internal fun aus(ed25519: ByteArray): Fingerabdruck {
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(Zweck.FINGERABDRUCK.toByteArray())
            sha.update(ed25519)
            return Fingerabdruck(sha.digest().copyOf(LAENGE))
        }

        /**
         * Liest einen Fingerabdruck als Text, mit oder ohne Bindestriche.
         *
         * @throws IllegalArgumentException wenn der Text kein Fingerabdruck ist.
         */
        fun ausText(text: String): Fingerabdruck {
            val ohne = text.replace("-", "")
            // 16 Bytes sind 128 Bit, also 26 Zeichen zu je 5 Bit; die letzten 2 Bit
            // füllt kodiere mit Nullen auf. dekodiere lehnt gesetzte Füllbits ab, sonst
            // stünden für denselben Fingerabdruck mehrere Texte (O, I und L liest es wie
            // beim Wiederherstellungsschlüssel als 0 und 1; das ergibt dieselben Bytes).
            require(ohne.length == 26) { "Fingerabdruck hat ${ohne.length} statt 26 Zeichen" }
            val bytes = try {
                Base32.dekodiere(ohne, LAENGE)
            } catch (e: UngueltigerWiederherstellungsschluessel) {
                throw IllegalArgumentException("Fingerabdruck: ${e.message}", e)
            }
            return Fingerabdruck(bytes)
        }
    }
}
