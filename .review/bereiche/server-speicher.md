# server-speicher
Pfade: server/internal/speicher/speicher.go, server/internal/speicher/firestore.go, server/internal/speicher/arbeitsspeicher.go, server/cmd/server/main.go
Tests: server/internal/speicher/vertrag_test.go, server/cmd/server/main_test.go
Doku: docs/b1-entwurf.md (Daten, Betrieb)
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-03 @ 3180671 (Lauf 5)
Änderungen bis: 2026-11-05 @ 136c64a (Lauf 8)

## Offen
- [minor] Plätze je Konto (E15, seit Lauf 8)
- [minor] `main_test`: Fälle „zu lange Kennung“ und `*,*` fehlen (Nit, seit Lauf 11)

## Entschieden
Nichts.

## Wissen
- Entscheidungen liegen als reine Funktionen vor (E10), der Vertragstest läuft gegen Arbeitsspeicher und Emulator.
