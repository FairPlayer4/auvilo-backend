package com.avlreminder.protokoll

/**
 * Zweck-Präfixe: Vor allem, was verschlüsselt oder signiert wird, steht der
 * Zweck. So passt ein Chiffrat oder eine Signatur für das eine nie für das
 * andere – auch wenn die Bytes dahinter zufällig gleich wären. Dasselbe Muster
 * wie beim Geräteschlüssel (proto/avlreminder/v1/anmeldung.proto).
 */
internal object Zweck {
    /**
     * Schlüssel-Backup (Format v2), verschlüsselt mit dem aus dem
     * Wiederherstellungsschlüssel abgeleiteten Backup-Schlüssel; dahinter die Konto-ID.
     */
    const val BACKUP = "avlreminder/backup/v2\n"

    /**
     * Schlüssel-Backup im alten Format v1: direkt mit dem Wiederherstellungsschlüssel
     * verschlüsselt. Nur noch zum Lesen, bis zur Sicherheitsphase (SE6, b2b-entwurf.md).
     */
    const val BACKUP_V1 = "avlreminder/backup/v1\n"

    /** HKDF-info: leitet aus dem Wiederherstellungsschlüssel den Backup-Schlüssel ab (Format v2, SE6). */
    const val BACKUPSCHLUESSEL = "avlreminder/backupschluessel/v2"

    /** Datensicherung, verschlüsselt mit dem Tresorschlüssel; dahinter die Konto-ID. */
    const val DATENSICHERUNG = "avlreminder/datensicherung/v1\n"

    /** Privater X-Wing-Schlüssel, verschlüsselt mit dem Tresorschlüssel; dahinter die Konto-ID. */
    const val XWING_SCHLUESSEL = "avlreminder/xwingschluessel/v1\n"

    /**
     * Ein Freigabe-Schlüssel, verpackt für den Personenschlüssel eines Mitglieds;
     * dahinter Freigabe, Version und Empfänger ([Umschlaege.info]).
     */
    const val UMSCHLAG = "avlreminder/umschlag/v2\n"

    /** Associated Data einer Operation; dahinter Freigabe und Version ([Operationen.zugehoerig]). */
    const val OPERATION_CHIFFRAT = "avlreminder/operationchiffrat/v1\n"

    /**
     * Signatur, mit der sich ein Gerät beim Server freischaltet; dahinter die
     * Geräte-ID (geraete.proto, MitWiederherstellungFreischalten).
     */
    const val FREISCHALTEN = "avlreminder/freischalten/v1\n"

    /** HKDF-info: leitet aus dem Wiederherstellungsschlüssel den Freischaltschlüssel ab (schluessel.proto). */
    const val FREISCHALTSCHLUESSEL = "avlreminder/freischaltschluessel/v1"

    /** Vor dem öffentlichen Ed25519-Schlüssel, aus dem der Fingerabdruck entsteht (E-B3-1). */
    const val FINGERABDRUCK = "avlreminder/fingerabdruck/v1\n"
}

/**
 * Wofür eine Signatur mit dem Personenschlüssel gilt (B3, docs/b3-entwurf.md).
 * Der QR-Code eines Kontakts ist nicht signiert (E-B3-3); er enthält nur den
 * Fingerabdruck, und das Bündel vom Server ist signiert.
 */
enum class Signaturzweck(internal val praefix: String) {
    /** Operationen in einer Freigabe (E-B3-6, operation.proto). */
    OPERATION("avlreminder/operation/v1\n"),

    /** Ein Umschlag für ein Mitglied einer Freigabe (E-B3-4, signiert.proto). */
    UMSCHLAGINHALT("avlreminder/umschlaginhalt/v1\n"),

    /** Das Bündel der öffentlichen Schlüssel (E-B3-1, signiert.proto). */
    PERSONENBUENDEL("avlreminder/personenbuendel/v1\n"),

    /** Ein Eintrag im Geräte-Log (E-B3-2, signiert.proto). */
    GERAETELOG("avlreminder/geraetelog/v1\n"),
}
