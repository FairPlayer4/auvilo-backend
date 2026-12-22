# server-freischaltung
Pfade: server/internal/dienst/freischaltung.go, server/internal/freischaltung/freischaltung.go, server/internal/dienst/schluessel.go
Tests: server/internal/dienst/freischaltung_test.go, server/internal/freischaltung/*_test.go, server/internal/dienst/schluessel_test.go
Doku: docs/b2b-entwurf.md E-B2b-13, geraete.proto, schluessel.proto
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-05 @ 136c64a (Lauf 8)
Änderungen bis: 2026-11-08 @ 7b994a4 (Lauf 9)

## Offen
Nichts.

## Entschieden
- 2026-11-03: Schlüssel-Backup-Version ab 1 nach Löschen (kein Grabstein).
- 2026-11-06: Erstes Backup eines nicht freigeschalteten Geräts nur, wenn das Konto kein freigeschaltetes, ungesperrtes Gerät hat.
- 2026-11-09: Der Server prüft die Version vor „geschützt“ und schaltet beim ersten Backup frei.

## Wissen
Nichts.
