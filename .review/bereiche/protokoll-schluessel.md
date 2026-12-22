# protokoll-schluessel
Pfade: client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Personenschluessel.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Schluesselbund.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/SymmetrischerSchluessel.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Tink.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Wiederherstellungsschluessel.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Zweck.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Datensicherung.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Geraetenachrichten.kt, proto/testvektoren/**
Tests: client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Personenschluessel*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Schluesselbund*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Symmetrischer*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Wiederherstellungsschluessel*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Datensicherung*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Geraetenachrichten*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/BackupV2*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/InhaltTestvektoren*.kt
Doku: docs/b2-entwurf.md, docs/b2b-entwurf.md, docs/formate.md, backup.proto
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-18 @ db22b1a (Lauf 11)

## Offen
- [minor] Test `toString verrät den Schlüssel nicht` hängt am wörtlichen Text (Nit, seit Lauf 11)

## Entschieden
- 2026-11-02: Wiederherstellungsschlüssel vor dem Hochladen zeigen und bestätigen lassen.
- 2026-11-18: Rollback des Schlüssel-Backups ist eine bekannte Grenze.

## Wissen
- Formate wurden in Lauf 11 unabhängig in Python nachgerechnet. Danach kam Format v2 (SE6, 2026-11-23).
