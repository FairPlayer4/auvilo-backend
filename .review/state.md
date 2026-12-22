# Review-Gedächtnis
Letzter Lauf: 2026-12-22 @ b7a261e   Laufzähler: 12
Ausgangsbranch: develop
Letztes Architektur-Review: Lauf 12

## Vorgemerkt
- Änderungen seit dem letzten Lauf ungeprüft: `server-speicher`, `infra`, `schnittstelle-backup`, `bau-ci`.
- Nach der Antwort auf Frage 1 (Format des Teilens): `schnittstelle-teilen` und `protokoll-teilen` erneut, mit dem neuen Format.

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
| Test hängt an der geprüften Konstante | 2, 3, 4, 5, 11, 12 | Regel in go-review.md und CLAUDE.md (2026-11-02) | teils, beim Teilen gefixt, übriger alter Code nie durchsucht |
| Schutz nur positiv geprüft (Wirkung der Ablehnung ungetestet) | 7, 8, 9, 10, 11, 12 | – | – |
| `// KRITISCH:`-Zweig ohne Test | 11 | – | – |
| Attrappe bildet die Serverregel nicht nach | 9, 10, 11, 12 | gemeinsame Attrappe und Vertragstest (E-B3e-9, beschlossen 2026-12-22, mit B3e-1) | – |
| Entwürfe und Datenschutz-Doku laufen dem Code hinterher | 11 | – | – |
| Abläufe entstehen außerhalb von `protokoll` | 4, 5, 8, 10, 12 | Regel in CLAUDE.md; `ImportregelTest` hält Netz und Dateien aus `protokoll` (2026-12-22); Test gegen Vertrauensregeln in der App mit B3e (E-B3e-6) | nein, ab Lauf 13 prüfen |
| `speicher.Speicher` und `dienst` wachsen | 4, 8 | kleine Schnittstellen je Dienst (E2, E10, 2026-11-10) | ja, in Lauf 12 nicht beobachtet |

## Empfehlungen
| Nr. | seit Lauf | Empfehlung | Aufwand | Stand |
|---|---|---|---|---|
| B-E1 | 11 | Sitzungs-Token v2: Ablaufzeit mitsignieren, Kennung mit eigenem Label ableiten | klein | auf der Checkliste zur Sicherheitsphase |
| B-E4 | 12 | Vertrauensregeln des Teilens aus der App nach `protokoll`, samt Kontakt ohne X-Wing | 1–2 Tage | beschlossen, b3e-entwurf.md |
| B-E5 | 12 | Format des Teilens: Erledigt je Person, stabiler Terminname, Gesendetes am Log erkennen, Testvektoren | 2–3 Tage | beschlossen, b3e-entwurf.md |
| B-E6 | 12 | Liste „Sammlungen je Konto“ für `Aufraeumen` und Vertragstest; `cloud-loeschen` im Test-Client streichen | 1 Tag | vor der Sicherheitsphase |
| B-E7 | 12 | Gemeinsamer Vertragstest für Go-Server und Kotlin-Attrappen | 1 Tag | beschlossen, b3e-entwurf.md |
| B-E8 | 12 | Holen nach Bytes begrenzen oder Egress-Alarm an den Kill-Switch; nur neue Operationen holen | ½–1 Tag | offen |
| B-E9 | 12 | Fehlerarten als `sealed class` | ½–1 Tag | offen |
| B-E10 | 12 | App: `CloudBackup` teilen, gemeinsamer Ablauf mit `CloudShares` | 1 Tag | offen |

## Offene Fragen an den Entwickler
Keine aus dem Review. Vier Fragen zum Entwurf stehen in docs/b3e-entwurf.md.

## Getroffene Entscheidungen
- 2026-12-22: `stand.md` wird nicht gekürzt (B-E2); die Länge ist kein Fund.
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
| 12 (Verbund) | 8 | rund 45 | 0, 7 herabgestuft | 0 von 9 | 9 |
