# server-konto
Pfade: server/internal/dienst/konto.go
Tests: server/internal/dienst/konto_test.go, server/internal/dienst/aufraeumen_test.go
Doku: docs/anforderungen.md B1, P5, Kap. 11 (2026-11-12, 2026-11-14); docs/datenschutz/; konto.proto
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-18 @ db22b1a (Lauf 11)

## Offen
Nichts.

## Entschieden
- 2026-11-19: `KontoLoeschen` meldet gelöscht, sobald der Zugang gesperrt ist; der Rest kommt im Lauf, der Client prüft nach einem Fehler per `SitzungErneuern`.
- 2026-11-19: Der Lauf löscht Sicherungen und Schlüssel-Backups ohne Konto nach 1 h.

## Wissen
- Ab dem Termin bis zum nächsten Lauf (bis 24 h) ist das Konto nutzbar, Abbrechen aber abgelehnt.
