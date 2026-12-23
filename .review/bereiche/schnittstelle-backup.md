# schnittstelle-backup
Pfade: proto/avlreminder/v1/anmeldung.proto, proto/avlreminder/v1/datensicherung.proto, proto/avlreminder/v1/diagnose.proto, proto/avlreminder/v1/geraete.proto, proto/avlreminder/v1/konto.proto, proto/avlreminder/v1/schluessel.proto, proto/avlreminder/inhalt/v1/backup.proto, proto/avlreminder/inhalt/v1/datensicherung.proto, ../avlreminder/app/src/main/java/com/avlreminder/cloud/CloudServer.kt, ../avlreminder/app/src/main/java/com/avlreminder/cloud/CloudErrors.kt, ../avlreminder/gradle/backend-commit.txt
Tests: client/verbindung/src/test/kotlin/com/avlreminder/verbindung/AdapterTest.kt, ../avlreminder/app/src/test/java/com/avlreminder/cloud/ConnectCloudServerTest.kt
Doku: docs/b2b-entwurf.md, ../avlreminder/docs/cloud-entscheidungen.md
Schaden: hoch
Testlage: mittel
Zuletzt: 2026-11-09 @ 39a699c (Lauf 10)

## Offen
Nichts.

## Entschieden
- 2026-11-10: `Fehlergrund` als Error-Detail zurückgestellt (anforderungen.md).

## Wissen
- Die App baut `client/` per Composite Build und hält den Stand in `gradle/backend-commit.txt` fest.
- Der in Lauf 10 geprüfte App-Commit fehlt seit der bereinigten Historie (Umzug 2026-11-23); es zählt das Datum.
