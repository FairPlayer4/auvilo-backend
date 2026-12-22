# protokoll-ablauf
Pfade: client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Sicherungsablauf.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Einrichtung.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/KontoLoeschen.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/CloudLoeschen.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Diagnose.kt
Tests: client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Sicherungsablauf*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Einrichtung*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Freischaltung*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/KontoLoeschen*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/CloudLoeschen*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Diagnose*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/ModulgrenzeTest.kt
Doku: docs/b2b-entwurf.md, proto-Kommentare
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-03 @ 3180671 (Lauf 5)
Änderungen bis: 2026-11-08 @ 7b994a4 (Lauf 9)

## Offen
- [minor] `CloudLoeschen.kt` und `ServerKonto` gibt es noch, obwohl *Konto löschen* sie ersetzt hat (Nit, seit Lauf 11)

## Entschieden
- 2026-11-03: Wiederherstellen = Übernehmen, gesehene Zähler; Löschen in `protokoll` behält den Zähler.
- 2026-11-07: Ablehnung gemerkt, automatische Sicherung ruht. 2026-11-09: abgelehnte fremde Fassung ruht.

## Wissen
- Lauf 11 hat `KontoLoeschen` geprüft.
