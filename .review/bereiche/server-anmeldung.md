# server-anmeldung
Pfade: server/internal/anmeldung/anmeldung.go, server/internal/geraeteschluessel/geraeteschluessel.go, server/internal/sitzung/interceptor.go, server/internal/sitzung/sitzung.go, server/internal/dienst/dienst.go, server/internal/dienst/freigabe.go, server/internal/dienst/richtlinie.go, server/internal/dienst/geraete.go
Tests: server/internal/anmeldung/*_test.go, server/internal/geraeteschluessel/*_test.go, server/internal/sitzung/*_test.go, server/internal/dienst/dienst_test.go, server/internal/dienst/freigabe_test.go, server/internal/dienst/richtlinie_test.go, server/internal/testhilfe/**
Doku: docs/b1-entwurf.md, docs/anforderungen.md ID7/ID8, proto-Kommentare
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-03 @ 3180671 (Lauf 5)
Änderungen bis: 2026-11-18 @ db22b1a (Lauf 11)

## Offen
- [minor] Signatur des Sitzungs-Tokens ohne Ablaufzeit, Token v2 (Empfehlung B-E1, seit Lauf 11)
- [minor] Keine Drossel beim Laden der Google-Schlüssel (seit Lauf 1)

## Entschieden
- 2026-11-01: Wiederholte Anfragen im Zeitfenster sind bewusst erlaubt; Geräte-IDs dürfen in Logs stehen; IP-Adressen 30 Tage im Anfrage-Log (anforderungen.md Kap. 11). Token, `sub` und Inhalte bleiben verboten.
- 2026-11-03: Neuanmeldung nach Sperren ist bekannte Grenze bis vor echten Daten; Sitzung vor dem Lesen geprüft.
- 2026-11-06: Sitzungen 200 je Gerät und Tag; Interceptor prüft „gesperrt“; höchstens 10 offene Geräte je Konto. 2026-11-09: höchstens 10 neue Geräte je Konto und Tag.
- 2026-11-19: Die Google-Kennung kommt nie ins Log, auch nicht gekürzt.
- Desktop-Client-ID bleibt bis zur Sicherheitsphase.

## Wissen
Nichts.
