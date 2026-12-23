# bau-ci
Pfade: .github/**, .golangci.yml, .gitattributes, .gitignore, server/Dockerfile, server/go.mod, server/go.sum, proto/buf.yaml, proto/buf.gen.yaml, client/*.kts, client/*/build.gradle.kts, client/gradle/**, client/gradle.properties, client/gradlew, client/gradlew.bat, werkzeuge/**, server/.dockerignore, client/.gitattributes
Tests: .github/workflows/**
Doku: docs/anforderungen.md Q4, docs/entwicklungsumgebung.md
Schaden: mittel
Testlage: mittel
Zuletzt: 2026-11-03 @ 3180671 (Lauf 5)
Änderungen bis: 2026-11-05 @ 136c64a (Lauf 8)

## Offen
Nichts.

## Entschieden
- 2026-11-01: Keine Pflicht-Statuschecks, Konvention reicht. `FILE_SAME_JAVA_*` in `proto/buf.yaml` ist gewollt.

## Wissen
- `werkzeuge/diagnose-holen.sh` ist nur von Hand geprüft (Lauf 7).
