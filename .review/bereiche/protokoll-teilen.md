# protokoll-teilen
Pfade: client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Freigabeinhalt.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Freigaben.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Freigabeverwaltung.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Geraetelog.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Identitaet.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Kontakte.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Logpruefung.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Operationen.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Personenbuendel.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Umschlaege.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/XwingSchluessel.kt, client/protokoll/src/main/kotlin/com/avlreminder/protokoll/Fingerabdruck.kt
Tests: client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Freigabe*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Geraetelog*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Identitaet*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Kontakte*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Logpruefung*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Operationen*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Personenbuendel*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Umschlaege*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Xwing*.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/ErsatzXwing.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/TinkHilfe.kt, client/protokoll/src/test/kotlin/com/avlreminder/protokoll/Fingerabdruck*.kt
Doku: docs/b3-entwurf.md, docs/anforderungen.md 4.6 (B3-1 bis B3-9), docs/formate.md
Schaden: hoch
Testlage: mittel
Zuletzt: 2026-12-22 @ b7a261e (Lauf 12)

## Offen
- [major] Hat ein Kontakt plötzlich kein X-Wing mehr, geht mit ihm nichts Neues zu teilen, und die Meldung beschuldigt den Server, `Personenbuendel.kt` › `pruefeNachfolgerVon` (seit Lauf 12, B-E4). Prüfung nicht streichen (E-B3-1/E-B3-5), es fehlen Fehlerfall und Zustimmung
- [minor] Ein gesperrtes Gerät kann sich selbst wieder als freigeschaltet eintragen, `Geraetelog.kt` › `eintragen`, `pruefen` (seit Lauf 12, vor B4 klären; ein abgebrochenes `signOut` heilt heute genau dadurch)
- [minor] Neue Identität eines Kontakts macht alte Freigaben dauerhaft gestört (seit Lauf 12)
- [minor] B3-4 fehlt: `ausGeheimenBytes` prüft den Keyset-Typ nicht (seit Lauf 12)
- [minor] Uhrzähler läuft über, wenn ein Mitglied `Int.MAX` schreibt, `Freigaben.kt` › `operation` (seit Lauf 12)
- [minor] Klassische Freigabe nimmt X-Wing-Umschläge an, entgegen B3-9, `stufeFuer` (seit Lauf 12)
- [minor] Bündelversion `Long.MAX` legt die eigene Identität fest; beim ersten Scan kann ein altes Bündel ohne X-Wing kommen (seit Lauf 12)
- [test] `FreigabenTest.FalscherServer` bildet die Wiederholungsregeln des Servers nicht nach (seit Lauf 12, B-E7)

## Entschieden
Nichts.

## Wissen
Nichts.
