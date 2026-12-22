# killswitch
Pfade: infra/killswitch/**, !infra/killswitch/*_test.go
Tests: infra/killswitch/*_test.go
Doku: docs/anforderungen.md KO3 und ID8, docs/stand.md
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-03 @ 3180671 (Lauf 5)
Änderungen bis: 2026-11-18 @ db22b1a (Lauf 11)

## Offen
- [minor] Herkunft der Budget-Meldung wird nicht geprüft, optional (E7, seit Lauf 1)
- [minor] `EntscheideAlarm` (KRITISCH) nur über `TestVerarbeite` geprüft (seit Lauf 11)

## Entschieden
- 2026-11-01: `EXCLUDE_ALL_CREDITS` bleibt, auch das Gratis-Kontingent zählt.
- 2026-11-03: WARN nur bei Eingriff (ab 100 %). 2026-11-05: Sperren ohne actAs über `allUsers`.
- 2026-11-19: Der Anfrage-Alarm bleibt bei 10.000/h und ist für jeden billig auslösbar (bewusst, anforderungen.md Kap. 11).

## Wissen
- Sperren, Trennen ab 150 % und der Pfad Anfrage-Alarm sind in der Cloud getestet (stand.md).
