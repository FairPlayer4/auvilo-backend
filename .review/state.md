# Review-Gedächtnis
Letzter Lauf: 2026-11-18 @ db22b1a   Laufzähler: 11
Ausgangsbranch: develop
Letztes Architektur-Review: Lauf 8

## Vorgemerkt
- Etappe B3 (Teilen) ist komplett neu seit Lauf 11: `server-teilen`, `protokoll-teilen`, `schnittstelle-teilen`.
- Architektur-Review ist in Lauf 12 fällig. Prüfen, ob `speicher.Speicher` und `dienst` nach dem Umbau vom 2026-11-10 klein bleiben und ob Regeln des Teilens in der App statt in `protokoll` entstehen.

## Beabsichtigte Architektur
Vom Entwickler bestätigt am 2026-11-01.

- **Monorepo:** `proto/` (Schnittstelle, Protobuf/Connect mit buf), `server/` (Go), `client/` (Kotlin: `protokoll` ohne Netz/Android, `verbindung` mit Connect-Adaptern, `testclient` nur CLI und Dateiablage), `infra/` (OpenTofu und Hilfsfunktionen wie `killswitch`), `docs/`.
- **Abhängigkeitsregeln:**
  - Server und Client hängen nur über `proto/` zusammen.
  - Krypto und Konfliktauflösung liegen ausschließlich im Client.
  - Der Server ist „dumm“: Anmeldung, Mitgliedschaft prüfen, Log anhängen, ausliefern, KI-Proxy. Er versteht keine Inhalte.
  - Funktionen in `infra/` sind vom Server unabhängig.
- **Vertrauensgrenzen:**
  - Internet → Cloud Run: nur mit Anmeldung.
  - Budget → Pub/Sub → Kill-Switch: nur intern.
  - GitHub → GCP über Workload Identity Federation: nur Repo plus `main`.
  - Klartext erreicht den Server nur über den KI-Proxy, nach Freigabe.
- **Konventionen:**
  - Reine Logik getrennt von GCP-Aufrufen (Interface beim Verwender, Attrappen in Tests).
  - Tests tabellengetrieben, deutsche Testfallnamen, Ablehnungsfälle.
  - Kritischer Code ist mit `// KRITISCH:` markiert.
  - Alle Ressourcen nutzen `var.region` (Positivliste EU-Regionen).
  - Keine Inhalte in Logs, Logs nur in der EU.
  - Die proto-Kommentare sind maßgeblich für Bytes, Kodierung und Fehlercodes (seit Lauf 3).

## Trends
| Muster | beobachtet in Lauf | Riegel | wirkt? |
|---|---|---|---|
| Test hängt an der geprüften Konstante | 2, 3, 4, 5, 11 | Regel in go-review.md und CLAUDE.md (2026-11-02) | teils, alter Code nie durchsucht |
| Test kann nicht rot werden oder trifft die Grenze nicht | 5, 6, 7 | – | seit Lauf 8 nicht beobachtet |
| Schutz nur positiv geprüft (Wirkung der Ablehnung ungetestet) | 7, 8, 9, 10, 11 | – | – |
| `// KRITISCH:`-Zweig ohne Test | 11 | – | – |
| Attrappe bildet die Serverregel nicht nach | 9, 10, 11 | gemeinsamer Fake empfohlen; Regel fürs erste Schlüssel-Backup in beiden Attrappen | – |
| Entwürfe und Datenschutz-Doku laufen dem Code hinterher | 11 | – | – |
| Abläufe entstehen außerhalb von `protokoll` | 4, 5, 8, 10 | Regel in CLAUDE.md | beim App-Review prüfen |
| `speicher.Speicher` und `dienst` wachsen | 4, 8 | kleine Schnittstellen je Dienst (E2, E10, 2026-11-10) | in Lauf 12 prüfen |
| stand.md wird Tagebuch | 6, 8, 10 | Kürzungsplan in runs/2026-11-09.md | nein |

## Empfehlungen
| Nr. | seit Lauf | Empfehlung | Aufwand | Stand |
|---|---|---|---|---|
| B-E1 | 11 | Sitzungs-Token v2: Ablaufzeit mitsignieren, Kennung mit eigenem Label ableiten | klein | auf der Checkliste zur Sicherheitsphase |
| B-E2 | 6 | stand.md kürzen (Plan in runs/2026-11-09.md) | klein | offen |
| B-E3 | 10 | Übrige Tests aus R5 und minor-Funde am Cloud-Backup der App (Rückfrage hält den Mutex, halb gescheitertes Löschen, `cannotActOnServer`, `compareNow`, W-7-Reihenfolge, `beforeName`, `takeIfDue`, `RestoreFiles`) | mittel | liegt jetzt im Gedächtnis der App (`app-cloud`, `app-restore`) |

## Offene Fragen an den Entwickler
Keine.

## Getroffene Entscheidungen
- 2026-11-01: Architekturbild bestätigt; `.review/` wird versioniert.
- 2026-11-18: Der review-loop darf `review/<datum>` anlegen (trotz „Feature-Branches nur nach Bestätigung“). Kein Push, kein Merge.
- 2026-11-02: Regel „Tests prüfen Verhalten, nicht die Konstante“.
- 2026-11-03: SE1 meint Sync-Operationen ab B3; SE3 ohne eigenen Scanner.
- 2026-11-18: Umschlag ohne Absenderbindung und Typprüfung war bis B3 bekannt (Vorgaben B3-2 bis B3-4). Mit B3 zu prüfen.
- 2026-11-09: R2 bis B3, R4 erledigt durch *Dieses Gerät abmelden*; *Cloud-Daten löschen* sperrt alle Geräte.

## Kennzahlen
| Lauf | Einheiten | Funde ab minor | abgelehnt/widerlegt | Mutanten unentdeckt | offene Empfehlungen |
|---|---|---|---|---|---|
| 11 | 3 | 11 | 2 | 2 von 9 | 1 |
