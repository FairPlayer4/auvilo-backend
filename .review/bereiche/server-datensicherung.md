# server-datensicherung
Pfade: server/internal/datensicherung/*.go, !server/internal/datensicherung/*_test.go, server/internal/kontingent/*.go, !server/internal/kontingent/*_test.go, server/internal/dienst/datensicherung.go
Tests: server/internal/datensicherung/*_test.go, server/internal/kontingent/*_test.go, server/internal/dienst/datensicherung_test.go, server/internal/dienst/tageslimit_test.go
Doku: docs/b2b-entwurf.md, datensicherung.proto
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-05 @ 136c64a (Lauf 8)
Änderungen bis: 2026-11-08 @ 7b994a4 (Lauf 9)

## Offen
- [minor] 30 s bei 8 MiB nicht gemessen (E4, seit Lauf 6)

## Entschieden
- 2026-11-03: Fassungen 200, stündlich. 2026-11-05: Upload 48 je Tag (E-B2b-12); Adapter unterscheiden „zu groß“ und „Tageslimit“ an der gesendeten Größe.
- 2026-11-06: Holen 50, Löschen 20 je Gerät und Tag.

## Wissen
Nichts.
