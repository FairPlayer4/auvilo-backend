# infra
Pfade: infra/*.tf, infra/*.sh, infra/*.hcl, infra/.terraform.lock.hcl, infra/*.beispiel, infra/module/**
Tests: infra/tests/**
Doku: docs/anforderungen.md 4.3, 5, 6; docs/gcp-einrichtung.md; docs/stand.md
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-03 @ 3180671 (Lauf 5)
Änderungen bis: 2026-11-05 @ 136c64a (Lauf 8)

## Offen
- [minor] Kein Skript-Check für Cloud-Run-Regeln (Leerlauf 0 €) (E5, seit Lauf 6)
- [minor] Job `aufraeumen` kann mit `datastore.user` das Chiffrat des Schlüssel-Backups lesen (Nit, seit Lauf 11)

## Entschieden
- 2026-11-01: Kosten vor Verfügbarkeit, `tofu apply` öffnet gesperrte Dienste nicht (Modul `oeffentlich`).
- 2026-11-03: Bucket ohne Soft Delete; `GOMEMLIMIT=192MiB`, Parallelität 80; Absenz-Alarm 23,5 h; Löschschutz vor echten Daten.
- 2026-11-06: Egress-Alarm 1 GiB in 23 h. 2026-11-07: 2 Instanzen bleiben.
- Pfeffer: Wiederherstellung am 2026-11-07 geprobt, Offline-Kopie seit 2026-11-08.

## Wissen
- `infra/aufraeumen.tf` und der Anfrage-Alarm waren in Lauf 11 dran.
