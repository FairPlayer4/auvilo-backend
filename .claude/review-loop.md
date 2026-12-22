# Review-Loop-Konfiguration

## Budget
- Review-Einheiten pro Lauf: 3
- Architektur-Review: jeder 4. Lauf
- Mutations-Stichproben pro Lauf: 2

## Git
- Basisbranch: `develop`

## Nachbar-Repos
- `../avlreminder`: die Android-App. Sie bindet `client/` als Composite Build ein. Das Backend wird zuerst gemergt; den Stand hält die App in `gradle/backend-commit.txt` fest.

Umfang: nur dieses Repo mit Schnittstelle

## Checks
- Maßgeblich ist die CI. Lokal dasselbe: `werkzeuge/pruefen.sh` (Git Bash, Docker).
- Kotlin: `cd client && ./gradlew check`; einzelner Test: `./gradlew :protokoll:test --tests '*Klasse'`
- Go nur im Container (wie `werkzeuge/pruefen.sh`), Firestore-Tests brauchen den Emulator.

## Anforderungsquellen
- `docs/` (zuerst `stand.md`, dann `anforderungen.md` und die Entwürfe), Kommentare in `proto/`, `CLAUDE.md`

## Ausschließen
`server/gen/**`, `**/build/**`

## Auto-Fix
- erlaubt: nur Kleinigkeiten
- nie anfassen: `infra/**`, `proto/**`, `proto/testvektoren/**`

## Projektkontext für den Reviewer
Experimentelles Backend für die Reminder-App: Go-Server auf Cloud Run mit Firestore und Cloud Storage,
Kotlin-Client für App und Test-Client. Inhalte sind Ende-zu-Ende-verschlüsselt, der Server versteht sie
nicht. Nicht vertrauenswürdig sind für den Server alle Anfragen, für den Client der Server und was andere
Mitglieder schreiben. Eigenbetrieb: Bis zur Sicherheitsphase gibt es nur Daten von Kevin. Kosten gehen vor
Verfügbarkeit. Bekannte Grenzen (`docs/stand.md`, „Bekannte Grenzen“ in den Entwürfen) nicht als Fund melden.
