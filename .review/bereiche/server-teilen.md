# server-teilen
Pfade: server/internal/dienst/teilen.go, server/internal/dienst/personen.go, server/internal/speicher/freigaben.go, server/internal/speicher/personen.go, server/internal/speicher/firestore_freigaben.go, server/internal/speicher/firestore_personen.go, server/internal/speicher/arbeitsspeicher_freigaben.go, server/internal/speicher/arbeitsspeicher_personen.go
Tests: server/internal/dienst/teilen_test.go, server/internal/dienst/personen_test.go, server/internal/speicher/freigaben_test.go, server/internal/speicher/personen_test.go, server/internal/speicher/vertrag_freigaben_test.go, server/internal/speicher/vertrag_personen_test.go
Doku: docs/b3-entwurf.md, docs/anforderungen.md 4.6, personen.proto, freigaben.proto
Schaden: hoch
Testlage: gut
Zuletzt: 2026-12-22 @ b7a261e (Lauf 12)

## Offen
- [minor] `OperationenHolen` ohne Grenze je Konto: rund 2 $ je Stunde möglich, der Egress-Alarm schickt nur eine Mail, `dienst/teilen.go` (seit Lauf 12, B-E8)
- [minor] Gleichzeitiges Kontolöschen hinterlässt ein totes Mitglied, das niemand wegräumt; Schritt 4 von `Aufraeumen` kennt die B3-Sammlungen nicht, `dienst/konto.go`, `speicher/firestore_freigaben.go` (seit Lauf 12, B-E6)
- [minor] Ein Mitglied kann den Umschlagplatz eines anderen mit Müll belegen, `speicher/freigaben.go` › `darfUmschlagAblegen` (seit Lauf 12)
- [minor] Speicherbedarf bei vielen vollen Abrufen (bis 1,6 MiB) mit 256 MiB nie gemessen (seit Lauf 12)

## Entschieden
Nichts.

## Wissen
- Der Dienst prüft die Freischaltung nicht selbst, nur `richtlinie.go`; der Speicher prüft nur die Mitgliedschaft.
- Beim Kontolöschen bleibt die Freigabe mit dem Rest der Mitglieder stehen (E-B3-9).
