# schnittstelle-teilen
Pfade: proto/avlreminder/v1/personen.proto, proto/avlreminder/v1/freigaben.proto, proto/avlreminder/v1/signiert.proto, proto/avlreminder/inhalt/v1/operation.proto, client/verbindung/src/main/kotlin/com/avlreminder/verbindung/Freigaben.kt, client/verbindung/src/main/kotlin/com/avlreminder/verbindung/Personen.kt, ../avlreminder/app/src/main/java/com/avlreminder/cloud/CloudIdentity.kt, ../avlreminder/app/src/main/java/com/avlreminder/cloud/CloudShares.kt, ../avlreminder/app/src/main/java/com/avlreminder/cloud/ShareCodec.kt
Tests: client/verbindung/src/test/kotlin/com/avlreminder/verbindung/AdapterTest.kt, ../avlreminder/app/src/test/java/com/avlreminder/cloud/CloudSharesTest.kt, ../avlreminder/app/src/test/java/com/avlreminder/cloud/ShareCodecTest.kt, ../avlreminder/app/src/test/java/com/avlreminder/cloud/SharingFakes.kt
Doku: docs/b3-entwurf.md, ../avlreminder/docs/design.md 18
Schaden: hoch
Testlage: mittel
Zuletzt: 2026-12-22 @ b7a261e (Lauf 12)
Nachbar-Stand: ../avlreminder @ 75c0294

## Offen
- [major] Geht die Antwort auf eine gespeicherte Operation verloren und nimmt die Person sie danach zurück, wird das nie gesendet, App `CloudShares.kt` › `compare` (seit Lauf 12, B-E5; die häufigere Variante ohne Netzfehler ist gefixt)
- [major] Ein dauerhaft scheiternder Abgleich ist am Reminder nicht zu sehen: gesperrtes Gerät, volle Freigabe (10.000), ungültiges Geräte-Log, `ShareTexts.warning` (seit Lauf 12)
- [minor] Verlorene Antwort beim Anlegen hinterlässt eine leere Freigabe, die das andere Handy bei jedem Abgleich neu öffnet (seit Lauf 12)
- [minor] Mehr als 8 KiB Änderungen gehen in mehreren Operationen hinaus, gemerkt wird erst nach der letzten; ein Abbruch dazwischen sendet die erste erneut (seit Lauf 12, B-E5)
- [minor] Löscht die einladende Person ihr Konto vor dem Annehmen, bleibt die Einladung stehen; nach *Annehmen* heißt es sofort „Nicht mehr geteilt“, `CloudShares.kt` (seit Lauf 12)
- [minor] Freigaben eines früheren eigenen Kontos blockieren neues Teilen, `ShareDao.active` (seit Lauf 12)
- [minor] Unlesbare Operationen gelten still als übernommen (seit Lauf 12)
- [minor] „Morgen erneut versuchen“ auch bei dauerhaften Grenzen, `CloudErrors.kt` (seit Lauf 12)
- [test] `FakeShareServer` wirft immer vor der Wirkung; „angekommen, Antwort verloren“ ist ungetestet (seit Lauf 12, B-E7)

## Entschieden
Nichts.

## Wissen
- S24 gegen den echten Server ist beim Teilen nie gelaufen, K50–K55 stehen aus (Stand 2026-12-22).
