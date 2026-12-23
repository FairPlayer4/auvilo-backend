# Entwurf Etappe B3: Teilen zwischen Personen

> Stand: 2026-12-18. **Bestätigt am 2026-12-18:** E-B3-1, E-B3-3, E-B3-4, E-B3-8
> und E-B3-9 (Kevin: „Ja, alle fünf Empfehlungen übernehmen“; auch in
> [anforderungen.md](anforderungen.md), Kap. 11), danach auch E-B3-2, E-B3-5, E-B3-6
> und E-B3-7 („Ja, alle vier auch bestätigen“). Grundlage: Anforderungen
> Kap. 3.2 (Kontakte und Freigaben), 3.3 (Synchronisation), 4.1 (Schlüsselmodell),
> 4.6 (B3-1 bis B3-9), Kap. 10 Frage 5 (X-Wing, Fallback) und Kap. 11 vom
> 2026-12-18 (B3 im Eigenbetrieb).

> **Änderung geplant:** Format der geteilten Werte und Vertrauensregeln, siehe
> [b3e-entwurf.md](b3e-entwurf.md) (Entwurf vom 2026-12-22).

## Ziel
Zwei Personen teilen einen Reminder, Ende-zu-Ende-verschlüsselt. Der Server
verteilt nur Chiffrate und entscheidet, wer zugreifen darf. Was geteilt wird und
wer etwas geändert hat, prüfen die Clients selbst, auch gegen einen manipulierten
Server.

Am Ende von B3:
- tauschen zwei Personen ihre Schlüssel persönlich per QR-Code aus (im Test-Client
  als Text) und vergleichen dabei den Fingerabdruck,
- legt eine Person eine Freigabe an, und beide ändern sie abwechselnd und
  gleichzeitig; beide Geräte kommen zum selben Stand,
- erkennt ein Client, wenn der Server Operationen weglässt, umsortiert oder
  Verläufe trennt, und meldet das,
- läuft der Umschlag mit X-Wing ab Android 17 und klassisch darunter, mit Hinweis
  (B3-9).

Gebaut und getestet wird im **Eigenbetrieb** mit Kevins Zweitkonto
([b2b-entwurf.md](b2b-entwurf.md), „Vor dem ersten weiteren Nutzer“). Die
Sicherheitsphase beginnt erst vor dem ersten echten Teilen.

Weiter **nicht** in B3 (Etappe B4): Push über FCM, Snapshots, Ablaufzeiten,
Person entfernen und Freigabe verlassen, Rotation des Freigabe-Schlüssels. Bis dahin
fragt die App selbst nach (S7), und das Log einer Freigabe wächst.

## Überblick

```
Person A (Gerät)                    Server                    Person B (Gerät)
─────────────────                   ──────                    ─────────────────
Bündel signieren ──────────────▶ Bündel (öffentlich) ◀─────── Bündel signieren
          ◀──── QR: Konto-ID + Fingerabdruck (persönlich, beide Richtungen) ────▶
Freigabe anlegen:
  Freigabe-Schlüssel erzeugen
  Umschlag je Mitglied ─────────▶ Mitgliederliste,
  Operation „angelegt“ ─────────▶ Umschläge, Log ───────────▶ Umschlag öffnen,
                                                              Log prüfen, anwenden
Änderung: Operation signieren,
  verschlüsseln ────────────────▶ anhängen (Nummer) ────────▶ holen, prüfen, mischen
```

Arbeitsteilung wie bisher: **Krypto nur im Client.** Der Server prüft Anmeldung,
Freischaltung, Mitgliedschaft, Format und Größe und vergibt die Reihenfolge im Log.
Die Mitgliederliste des Servers ist nur eine **Zugangssperre**; maßgeblich ist für
die Clients das signierte Log der Freigabe (F5, B3-1, Review vom 2026-11-05, E11).

## Entscheidungen

### E-B3-1: Öffentliches Bündel statt einzelner Schlüssel, Fingerabdruck nur über die Identität (bestätigt 2026-12-18)
Heute bildet `OeffentlicherPersonenschluessel.fingerabdruck()` den Hash über beide
öffentlichen Teile (Verpacken und Prüfen). Käme später der X-Wing-Schlüssel dazu
(Frage 5 (d)), änderte sich der Fingerabdruck, und jeder Kontakt müsste neu scannen.

**Entschieden:** Die **Identität** einer Person ist ihr Ed25519-Schlüssel; der
Fingerabdruck geht nur über ihn. Die Schlüssel zum Verpacken stehen in einem
**Bündel**, das die Person mit diesem Schlüssel signiert:

| Feld | Inhalt |
|---|---|
| `konto_id` | Konto der Person (bindet das Bündel an genau ein Konto) |
| `version` | steigt bei jeder Änderung; Clients nehmen nie eine kleinere an |
| `pruefen` | öffentlicher Ed25519-Schlüssel (Identität) |
| `verpacken_klassisch` | öffentlicher HPKE-Schlüssel mit X25519 (immer da, Fallback) |
| `verpacken_xwing` | öffentlicher HPKE-Schlüssel mit X-Wing, nur solange alle Geräte der Person X-Wing können (B3-9) |
| `signatur` | Ed25519 über alle Felder davor, Zweck `PERSONENBUENDEL` |

Der Server speichert das Bündel und gibt es jedem, der die Konto-ID kennt. Er kann
es nicht fälschen (Signatur), aber ein älteres ausliefern; dagegen hilft `version`:
Ein Client merkt sich je Kontakt die höchste gesehene Version. **KRITISCH:**
Verschwindet `verpacken_xwing` bei einem Kontakt, ist das eine Herabstufung und
braucht die Zustimmung aus E-B3-5, auch wenn die Signatur stimmt.

Kosten: Bis zur Sicherheitsphase nichts, weil dann alle Schlüssel neu entstehen.
Der Fingerabdruck in der App (A-15, „Schlüssel“ im Test-Client) ändert sich einmal.

### E-B3-2: Signiertes Geräte-Log der eigenen Geräte (B3-1, bestätigt 2026-12-18)
Seit E-B2b-13 entscheidet der Server, welche Geräte freigeschaltet sind. Ein
manipulierter Server könnte ein Gerät als freigeschaltet führen. An die Schlüssel
käme es nicht (die gibt es nur über das Schlüssel-Backup mit dem
Wiederherstellungsschlüssel oder per QR von einem eigenen Gerät), aber es bekäme
später Pushes und Metadaten, und die X-Wing-Regel aus E-B3-1 hängt an der Liste.

**Entschieden:** Jede Freischaltung und jede Sperre bekommt einen Eintrag, den ein
eigenes Gerät mit dem Personenschlüssel signiert: Geräte-ID, Fingerabdruck des
Geräteschlüssels, `kann_xwing`, Nummer, Hash des vorigen Eintrags. Wer schaltet frei?
- per `GeraetFreischalten`: das freischaltende Gerät signiert mit,
- per Wiederherstellungsschlüssel: das neue Gerät selbst, nachdem es das
  Schlüssel-Backup geöffnet hat.

Der Server hängt nur an und prüft die Nummer. Jedes Gerät vergleicht die Geräteliste
des Servers mit dem Log; weicht sie ab, gibt es ein Diagnose-Ereignis und einen
Hinweis, aber das Gerät folgt der Liste nicht (B3-1). Bestehende Geräte bekommen
ihren Eintrag beim ersten Start mit B3 nachträglich.

### E-B3-3: Kontakte per QR, beide Richtungen, ohne Kontaktliste auf dem Server (bestätigt 2026-12-18)
Der QR-Code enthält nur Formatversion, Konto-ID und Fingerabdruck (16 Byte), damit
er klein und gut lesbar bleibt. Das Bündel kommt vom Server und muss zum gescannten
Fingerabdruck passen (B3-7). Ein X-Wing-Schlüssel (1.216 Byte) passte zwar noch in
einen QR-Code, aber nur in einen sehr dichten.

- **Beide scannen einander**, denn jede Seite muss den Schlüssel der anderen prüfen.
  Im Test-Client: `kontakt-zeigen` gibt die Zeile als Text aus, `kontakt-hinzufuegen`
  nimmt sie an.
- **Kontakte liegen nur auf den eigenen Geräten** (und damit in der Datensicherung).
  Der Server führt keine Kontaktliste; er erfährt erst beim Teilen, wer mit wem.
  Das hält die Metadaten (4.2) klein.
- Wer eine Konto-ID kennt, kann sie in eine Freigabe aufnehmen. Kennen kann sie nur,
  wer den QR-Code gesehen hat. Annehmen muss die eingeladene Person trotzdem
  (E-B3-4).

### E-B3-4: Freigaben, Umschläge und Mitgliedschaft (bestätigt 2026-12-18)
- **Freigabe-ID** zufällig (128 Bit) vom anlegenden Gerät, damit Anlegen
  wiederholbar ist.
- **Freigabe-Schlüssel** XChaCha20-Poly1305 (Tink), mit Version (B3-6); in B3 nur
  Version 1.
- **Umschlag** je Mitglied: HPKE mit dem Bündel des Empfängers (X-Wing oder
  klassisch, E-B3-5). Zusätzliche Daten (B3-2): Freigabe-ID, Schlüsselversion,
  Konto-ID des Empfängers. Der Absender signiert den Umschlag (B3-3); der Empfänger
  prüft die Signatur gegen den Kontakt, bevor er öffnet. Auch für sich selbst legt
  man einen Umschlag ab, damit eigene weitere Geräte die Freigabe öffnen können.
- **Mitglieder** ändern sich nur über signierte Operationen im Log der Freigabe
  (F5). Der Server führt die Liste mit, um den Zugang zu sperren; ein Client
  vertraut ihr nicht, sondern rechnet sie aus dem Log nach.
- **Einladung annehmen:** Eine neue Freigabe erscheint beim Eingeladenen als
  „A möchte ‚…‘ mit dir teilen“ und wird erst nach Annehmen angezeigt. Ablehnen
  entfernt sie nur lokal (Verlassen kommt mit B4). Einladen kann nur, wer den
  Eingeladenen als Kontakt hat.
- **Rollen:** jedes Mitglied hat das Feld `rolle`, vorerst immer `mitglied` (F5).

### E-B3-5: Stufe je Freigabe und Herabstufung nur mit Zustimmung (B3-9, bestätigt 2026-12-18)
Die erste Operation einer Freigabe legt die **Stufe** fest: `xwing` oder
`klassisch`. Sie ist signiert wie jede Operation. Ein Client lehnt in einer
X-Wing-Freigabe klassische Umschläge ab, außer es gibt im Log eine Operation
„herabstufen“ und danach von **jedem bisherigen Mitglied** eine signierte
„Zustimmung“. Erst dann verpackt ein Mitglied den Schlüssel klassisch für das
ältere Gerät bzw. die neue Person. **KRITISCH** mit Ablehnungsfällen: fehlende
Zustimmung, Zustimmung eines Nicht-Mitglieds, Zustimmung vor der Herabstufung,
klassischer Umschlag ohne Herabstufung.

Weil die Regel im Client sitzt, kann der Server sie nicht umgehen: Unterschlägt er
einen X-Wing-Schlüssel, fällt das nach E-B3-1 auf, und ohne Zustimmungen nimmt
niemand den klassischen Umschlag an. Hochstufen kommt mit der Rotation (B4).

### E-B3-6: Operationen: erst signieren, dann verschlüsseln (bestätigt 2026-12-18)
Eine **Operation** (S1) ist ein Proto in `proto/avlreminder/inhalt/v1/` (nur
Clients lesen es) mit:
- `operation_id` (zufällig, macht Wiederholen idempotent, S7),
- `freigabe_id`, `schluessel_version`, `absender` (Konto-ID),
- `nummer`: fortlaufend je Absender und Freigabe, ohne Lücken (B3-5),
- `vorgaenger`: Hash der letzten Operation, die der Absender in der Reihenfolge des
  Servers kannte (B3-5),
- `uhr`: Hybrid Logical Clock (S3),
- `aenderungen`: eine oder mehrere Änderungen (E-B3-7),
- `signatur`: Ed25519 des Absenders über alles davor.

Erst wird signiert, dann das Ganze mit dem Freigabe-Schlüssel verschlüsselt
(AAD: Freigabe-ID, Schlüsselversion). Weil Freigabe-ID und Absender in den
signierten Daten stehen, kann kein Mitglied eine fremde Operation in eine andere
Freigabe kopieren oder als eigene ausgeben. Der Server sieht Absender, Größe und
Zeitpunkt, aber nicht, was geändert wurde (4.2).

**Lücken und getrennte Verläufe (B3-5):** Ein Client merkt sich je Absender die
letzte Nummer. Fehlt eine, oder ist ein `vorgaenger` nach vollständigem Holen
unbekannt, meldet er das (Hinweis und Diagnose-Ereignis), statt weiterzumachen.
Dieser Teil ist **KRITISCH** und wird tabellengetrieben mit einem Server-Doppel
getestet, das weglässt, umsortiert und Verläufe trennt.

### E-B3-7: Konflikte generisch in `protokoll`, Inhalt in der App (bestätigt 2026-12-18)
`protokoll` kennt keine Reminder. Es mischt drei Arten von Änderungen, und die App
bildet ihre Felder darauf ab:
- `FeldSetzen(pfad, wert)`: Last-Writer-Wins je Feld nach `uhr`, bei Gleichstand
  entscheidet die Konto-ID (S3),
- `ElementHinzufuegen(liste, element_id, wert)` und
  `ElementEntfernen(liste, element_id)`: Listen und Checklisten als Mengen
  (Entfernen gewinnt nur gegen Hinzufügen, die es gesehen hat),
- `MitgliedHinzufuegen`, `Herabstufen`, `Zustimmen` für die Verwaltung (E-B3-4,
  E-B3-5).

Werte sind Bytes, die nur die App deutet. So bleibt `protokoll` ohne Android und
ohne App-Modell (CLAUDE.md), und neue Felder brauchen kein neues Format. Eigenschaft
für die Tests: Gleiche Menge an Operationen in beliebiger Reihenfolge ergibt
denselben Stand.

### E-B3-8: Was zuerst geteilt wird (bestätigt 2026-12-18)
F4 lässt offen, was geteilt wird, bis die Reminder in der App fertig sind.
**Entschieden:** ein einzelner Reminder mit Text, Zeitplan, Checkliste und
Erledigt-Status; Verlauf und Nachweis-Text später. Fotos, Audio und Standort nie
(App 8.4). Das genaue Feld-Mapping steht in der App (design.md 18.1).

### E-B3-9: Konto löschen und Freigaben (bestätigt 2026-12-18)
Beim Löschen eines Kontos (B1, auch der tägliche Job `aufraeumen`):
- Bündel und Geräte-Log werden gelöscht,
- das Konto verschwindet aus den Mitgliederlisten, seine Umschläge werden gelöscht,
- eine Freigabe ohne Mitglieder wird ganz gelöscht (Umschläge und Log),
- **Operationen des Kontos in Freigaben anderer bleiben**: Sie sind Teil des
  gemeinsamen Inhalts und für den Server nur Chiffrat. Die Konto-ID daran ist
  danach keinem Konto mehr zuzuordnen.

Für die DSGVO-Dokumente (VVT, DSFA, Datenschutzerklärung) ist das eine neue
Verarbeitung „Teilen“; sie kommen vor dem ersten echten Teilen dazu
([datenschutz/README.md](datenschutz/README.md)).

## Stand der Umsetzung
**B3a umgesetzt (2026-12-18, develop):** Bündel und Fingerabdruck (E-B3-1),
Geräte-Log (E-B3-2), Kontakte im Test-Client (E-B3-3), Server mit `PersonenDienst`,
Geräte-Log und Löschen bei Konto löschen (E-B3-9). Deployt am 2026-12-18 (PR #13,
`server-00029-f72`). **In der Cloud getestet am 2026-12-18** mit dem Test-Client: Testkonto (Gerät `cloud-pc`) und neues Zweitkonto (Geräte `zweit`, `zweit-2`, nur Testinhalte; Kennung in `werte.auto.tfvars`, Revision `server-00030-5f7`). Bündel veröffentlicht, erneuter Aufruf ohne neue Version; Kontaktzeilen in beide Richtungen angenommen, erneuter Scan und Aktualisieren geprüft. Abgelehnt: fremder Fingerabdruck (Warnung), eigene Zeile, Konto ohne Bündel, Tippfehler, unbekanntes Format. Geräte-Log: Einrichten, Freischalten und Sperren ergeben die Einträge 1–3, Liste und Log stimmen überein; beim Testkonto von vor B3 meldet der Vergleich das Gerät, das im Log fehlt. Gefunden: Die eigene Zeile endete mit Stacktrace (jetzt `KontaktcodeUngueltig`). Abweichungen vom Entwurf unten:
- **`GeraeteLogAnhaengen(eintrag)` ohne `erwartete_nummer`:** Die Nummer steht
  signiert im Eintrag; der Server liest sie dort und nimmt nur die nächste an
  (sonst `failed_precondition`). Höchstens 1000 Einträge je Konto, Abruf in Seiten
  zu 100.
- **Geräte-ID statt Fingerabdruck des Geräteschlüssels:** Die Geräte-ID wird schon
  aus dem Geräteschlüssel abgeleitet und ist damit sein Fingerabdruck; ein zweites
  Feld hätte nichts geprüft.
- **`signiert.proto`:** Bündel und Log-Eintrag liegen in einer eigenen Proto-Datei,
  die `protokoll` erzeugt (ohne Netz); `verbindung` nimmt sie von dort.
- **Kein Signaturzweck `kontakt/v1`:** Der QR-Code ist nicht signiert (E-B3-3), der
  Zweck war nie benutzt. Neu: `personenbuendel/v1`, `geraetelog/v1`
  ([formate.md](formate.md)).
- **Grenzen:** Bündel bis 4 KiB, Log-Eintrag bis 1 KiB, Signatur bis 256 Bytes. Ein
  Tageskontingent für `BuendelVeroeffentlichen` gibt es noch nicht (jede Version ist
  ein Schreibvorgang, nur freigeschaltete Geräte freigegebener Konten, ID7); es kommt
  mit den Kontingenten von B3b.
- **Test-Client:** Die Freischaltung schreibt einen Log-Eintrag, die Sperre auch
  (das eigene Gerät vorher, ein fremdes danach); `anmelden` veröffentlicht das
  Bündel und trägt das Gerät ein, wenn es fehlt. `kann_xwing` ist dort immer falsch.

**B3b-1 umgesetzt und deployt (2026-12-18, PR #14, `server-00031-hkm`):** `FreigabeDienst`
im Server mit Grenzen und Tageskontingenten, Konto löschen für Freigaben; in
`protokoll` Umschläge (`Umschlaege`), Operationen (`Operationen`), die Verwaltung
aus dem signierten Log (`Freigabeverwaltung`, E-B3-5) und der Ablauf
(`Freigaben`); Adapter `ServerFreigaben`; Test-Client `freigabe-*` (nur klassisch).
**In der Cloud getestet am 2026-12-18** mit dem Test-Client, Testkonto (`cloud-pc`)
und Zweitkonto (`zweit`), Sitzungen mit dem Geräteschlüssel erneuert: klassische
Freigabe angelegt, beide schreiben, beide lesen alle Operationen (Signatur und
Entschlüsselung geprüft, Mitglieder aus dem signierten Log stimmen mit dem Server
überein). Abgelehnt: Aufnehmen eines Mitglieds, Nicht-Kontakt bei Anlegen und
Aufnehmen, doppeltes Mitglied, Zustimmen ohne Herabstufung, unbekannte Freigabe
(nicht gefunden). **Gefunden:** Eine klassische Freigabe ließ sich herabstufen. Die
anderen Geräte lehnten die Operation ab (Warnung, sie zählt nicht), aber der Client
hätte sie nicht senden dürfen. Jetzt prüft `Freigaben` vor dem Senden mit den Regeln
der Verwaltung und wirft `FreigabeAktionUnzulaessig` (auch statt der Stacktraces
bei „schon Mitglied“ und „nicht im Log“). Die Test-Freigabe behält die abgelehnte
Operation 4. Nicht in der Cloud getestet: Aufnehmen (kein drittes Konto), X-Wing und
die Herabstufung selbst (Test-Client nur klassisch; kommt mit der App in B3b-2).
Abweichungen und Ergänzungen:
- **X-Wing als Schnittstelle `XwingVerfahren`:** `protokoll` verpackt und prüft,
  das Verfahren selbst liefert die App (B3b-2). Die JVM-Tests nehmen dafür HPKE mit
  P-256 (`ErsatzXwing`), damit eine vertauschte Stufe auffällt.
- ~~X-Wing-Feld im Schlüssel-Backup schon in B3b-1~~ (`person_entpacken_xwing`):
  in B3b-2 wieder entfernt, siehe „Weg A“ unten.
- **Wer einen Umschlag öffnet, prüft ihn am Log:** Er gilt nur, wenn sich damit die
  erste Operation öffnen lässt, der Absender laut Log Mitglied ist und eine
  klassische Stufe in einer X-Wing-Freigabe vollständig herabgestuft ist.
  X-Wing-Umschläge werden zuerst versucht.
- **Herabstufung:** Nötig sind alle, die beim Antrag Mitglied sind; wer sie
  beantragt, hat damit zugestimmt. Später Aufgenommene zählen dafür nicht. Gibt es
  mehrere offene Anträge, zählt jede Zustimmung nur für ihren.
- **Eine Operation zählt ganz oder gar nicht:** Ist eine ihrer Änderungen nicht
  erlaubt, gilt keine (der Client zeigt sie als abgelehnt).
- **Tageskontingent für `BuendelVeroeffentlichen`** (aus B3a nachgeholt): 20 neue
  Versionen je Konto und Tag.

### B3b im Einzelnen (festgelegt 2026-12-18)
Aufgeteilt in zwei Teile, damit das Backend für sich fertig, geprüft und deployt ist:
- **B3b-1 (dieses Repo):** `FreigabeDienst` im Server, Umschlag mit Bindung und
  Signatur, Operationen, Verwaltung mit Stufe und Herabstufung in `protokoll`,
  Befehle im Test-Client (nur klassisch), Konto löschen für Freigaben.
- **B3b-2 (App-Repo, mit kleinem Backend-Teil):** X-Wing-Verfahren über Tink ab
  Android 17 mit Laufzeitprüfung, X-Wing-Schlüssel erzeugen und ablegen (Weg A),
  Emulator-Job API 37/34, Testvektoren aus Go (`crypto/hpke`).
  **App-Teil umgesetzt am 2026-12-19** (App-Repo, `develop`): `TinkXwing` in
  `app/…/cloud/` ist die `XwingPlattform` (HPKE mit X-Wing, HKDF-SHA256,
  ChaCha20-Poly1305, Tink-Präfix). Ein Gerät kann X-Wing nur ab API 37 *und* wenn ein
  Probelauf mit frischem Schlüssel gelingt. `laden` nimmt nur ein Keyset mit genau
  einem privaten X-Wing-Schlüssel, `verpacken` nur einen öffentlichen. Getestet in
  `TinkXwingGeraetTest` auf dem Emulator API 37 (Rundlauf, Go-Testvektoren aus
  `tools/xwing-vektoren`, Ablehnungen, `XwingSchluessel.besorgen` mit zwei Geräten,
  Umschlag mit Stufe X-Wing) und API 34 (gilt als älteres Gerät, erzeugt keinen
  Schlüssel), lokal und im CI-Job „X-Wing“. Was auf der JVM geht, prüft
  `TinkXwingTest` (Robolectric). In die Oberfläche (Teilen einschalten, `kann_xwing`
  im Geräte-Log, Hinweis für ältere Geräte) kommt es mit B3d.
  **Backend-Teil deployt am 2026-12-19** (PR #15, `server-00032-dm4`). Geprüft: der
  neue Endpunkt antwortet ohne Sitzung mit 401. Einen Rundlauf mit echtem Schlüssel
  gibt es erst mit der App, weil der Test-Client auf der JVM kein X-Wing hat.

**Weg A: Ablage des X-Wing-Schlüssels** (entschieden 2026-12-18, löst Frage 5 (d)
„ins Schlüssel-Backup“ ab). Das Schlüssel-Backup kann kein Gerät ändern (es
braucht den Wiederherstellungsschlüssel), und die übrigen eigenen Geräte kämen nicht
an einen neuen Schlüssel darin. Darum:
- `SchluesselDienst.XwingSchluesselAblegen` / `XwingSchluesselHolen`: ein Platz je
  Konto, nur einmal beschreibbar (`already_exists`), nur für freigeschaltete Geräte,
  höchstens 4 KiB. Der Server sieht nur das Chiffrat.
- Inhalt: das private X-Wing-Keyset (Tink, Binärformat), verschlüsselt mit dem
  Tresorschlüssel; zugehörige Daten `avlreminder/xwingschluessel/v1\n` + Konto-ID.
- Ablauf in `protokoll` (`XwingSchluessel.besorgen`): holen; gibt es keinen,
  erzeugen (Plattform) und ablegen; war ein anderes Gerät schneller, dessen
  Schlüssel holen. Erst danach kommt der öffentliche Teil ins eigene Bündel, und
  nur, wenn laut Geräte-Log alle Geräte X-Wing können (E-B3-2, `kann_xwing`).
- `BackupLoeschen` („Cloud-Daten löschen“) und Konto löschen entfernen den Platz
  mit; nach einem Neuanfang mit neuem Tresorschlüssel wäre der alte nicht mehr
  lesbar und blockierte den Platz.

Festgelegt, wo der Entwurf offen war:
- **Operationen schon in B3b:** Stufe, Herabstufen und Zustimmen sind Operationen
  (E-B3-5), und `FreigabeAnlegen` braucht die erste. Das Format kommt darum ganz
  nach E-B3-6 (auch Nummer, Vorgänger, Uhr und die Inhaltsänderungen aus E-B3-7);
  B3b prüft Signatur, Freigabe, Absender, Mitgliedschaft und Stufe. Lücken,
  getrennte Verläufe, Uhr und Mischen prüft B3c.
- **Konto löschen für Freigaben schon in B3b** (E-B3-9), weil ab jetzt Freigaben
  entstehen.
- **Einladung annehmen nur lokal**, wie Ablehnen: Der Server führt kein
  `angenommen`. Er bräuchte es nicht, und es wäre ein weiteres Metadatum.
- **Umschläge für bestehende Mitglieder:** neuer Aufruf `UmschlagAblegen`, damit
  nach einer Herabstufung ein Mitglied mit einem älteren Gerät einen klassischen
  Umschlag bekommt. Ein Umschlag wird nie ersetzt, nur ergänzt (je Version,
  Empfänger und Stufe einer).
- **Nicht-Mitglieder** bekommen bei jeder Freigabe `not_found`, auch wenn es sie
  gibt; so verrät der Server nicht, welche Freigaben existieren.
- **Der Server liest den Umschlag** (Freigabe, Version, Empfänger, Absender, Stufe)
  wie beim Bündel nur, um ihn richtig abzulegen; die Signatur prüfen die Clients.
- **Grenzen (ID8):** 20 Mitglieder je Freigabe, 100 Freigaben je Konto (auch als
  Eingeladener), Umschlag 4 KiB, Operation 16 KiB, 10.000 Operationen je Freigabe
  (bis zu den Snapshots in B4), 1.000 Operationen und 20 neue Freigaben je Konto und
  Tag, 100 Operationen je Abruf. Ein Reminder mit Checkliste braucht wenige KiB; die
  Tagesgrenzen erreicht nur ein Fehler oder ein Angriff.
- **Bekannte Grenze:** Wer eine Konto-ID kennt, kann das Konto ungefragt in
  Freigaben aufnehmen und so dessen 100 Plätze füllen (bei 20 neuen Freigaben am Tag
  in fünf Tagen). Abhilfe kommt mit dem Austreten in B4 (hier stand zuerst B3c, das
  widersprach „Bekannte Grenzen“); bis zur Sicherheitsphase kennen nur Kevins eigene
  Konten die IDs.

### B3c im Einzelnen (festgelegt 2026-12-19)
Nur `protokoll` und Test-Client; der Server bleibt, wie er ist (er speichert die
Operationen als Chiffrat). Konto löschen (E-B3-9) war schon in B3b vollständig.
**In der Cloud getestet am 2026-12-20** mit dem Test-Client gegen `server-00032-dm4`,
Testkonto (`cloud-pc`) und Zweitkonto (`zweit`), Sitzungen mit dem Geräteschlüssel
erneuert, nur Testinhalte. In der Freigabe aus B3b-1 (Operationen 1–4 ohne Gerät,
abgelehnte Operation 4) schrieben beide abwechselnd Felder, Listeneinträge, eine
Änderung und ein Entfernen (Operationen 5–11, Nummern je Gerät ab 1). Beide sehen
Wort für Wort dieselbe Ausgabe: gemischter Inhalt, keine Störung, die alte
Operation 4 weiter abgelehnt. Abgelehnt: Entfernen eines Elements, das nicht in der
Liste ist. Nachgestellt, dass der Server eine eigene Operation weglässt (lokale
Merkdatei kurz auf eine unbekannte Operation gesetzt): `freigabe` warnt, Schreiben
endet mit Exit 3; nach dem Zurücksetzen wieder ohne Störung. Echte Gleichzeitigkeit
lässt sich mit dem Test-Client nicht herstellen; die decken der Eigenschaftstest und
die Tabellen in `FreigabeinhaltTest` ab.
- **Nummer je Gerät statt je Absender** (Abweichung von E-B3-6): Neues Feld
  `geraet` in der Operation (Geräte-ID aus dem Geräte-Log); die Nummer zählt je
  Konto *und* Gerät. Sonst vergäben zwei eigene Geräte, die gleichzeitig schreiben,
  dieselbe Nummer, und das sähe aus wie eine Manipulation des Servers. Operationen
  aus B3b haben kein Gerät; sie zählen je Konto weiter wie bisher.
- **Log-Prüfung (`Logpruefung`, KRITISCH)** bei jedem Öffnen, in der Reihenfolge
  des Servers: (1) die Nummern eines Geräts laufen ab 1 ohne Lücke und ohne
  Wiederholung; (2) der Vorgänger steht weiter vorn im Log, leer nur bei der ersten
  Operation; (3) der Vorgänger liegt nicht vor der vorigen Operation desselben
  Geräts; (4) die letzte eigene Operation, die der Server angenommen hat, steht im
  Log. Dafür merkt sich jedes Gerät je Freigabe seine letzte angenommene Operation
  (`EigeneOperationenAblage`, nur lokal); ohne das fiele Weglassen am Ende nie auf.
- **„Statt weiterzumachen“** heißt: Ab der ersten Störung zählt nichts mehr für
  Verwaltung und Inhalt (davor alles), und das Gerät schreibt nicht mehr in die
  Freigabe (`LogGestoert`, auf allen Schreibwegen). Der Test-Client warnt; Hinweis
  und Diagnose-Ereignis kommen mit der App (B3d). Die Prüfung läuft bei jedem
  Öffnen neu: Liefert der Server das Fehlende nach, ist die Störung weg.
- **Mischen (`Freigabeinhalt`, E-B3-7):** `FeldGesetzt` nach Last-Writer-Wins in
  der Reihenfolge Uhr (Millisekunden, Zähler), Konto-ID, `operation_id`, Stelle in
  der Operation. So ist die Ordnung auf allen Geräten gleich und vollständig, auch
  bei gleicher Uhr im selben Konto. Listen als Menge (OR-Set): Eine Hinzufügung
  ist durch ihre `operation_id` bestimmt. `ElementEntfernt` nennt im neuen Feld
  `hinzufuegungen` die Hinzufügungen, die das Gerät gesehen hat, und nimmt nur
  diese weg; eine gleichzeitige bleibt. Ein Element ändern heißt: es mit derselben
  Element-ID neu hinzufügen; es gilt der Wert der jüngsten verbliebenen
  Hinzufügung. Operationen, die die Verwaltung ablehnt (z. B. eines
  Nicht-Mitglieds), zählen für den Inhalt nicht.
- **Uhr:** Die Hybrid Logical Clock baut `Freigaben` schon seit B3b (nie kleiner
  als die größte bekannte Uhr); B3c sichert das mit Test und Mutante ab. Eine
  Geräteuhr weit in der Zukunft zieht die Uhren aller mit, bricht aber die Ordnung
  nicht. Ein Mitglied, das mit falscher Uhr immer gewinnt, könnte ohnehin jedes
  Feld überschreiben; das ist keine neue Erlaubnis.
- **Schnittstelle in `protokoll`:** `Freigaben.aendern(freigabe, änderungen)` nur
  für Inhalte (ersetzt `anhaengen`), `Freigaben.entfernen(geöffnet, liste,
  element)` baut das Entfernen mit den gesehenen Hinzufügungen;
  `GeoeffneteFreigabe.inhalt` und `.stoerung`.
- **Test-Client:** `freigabe-feld`, `freigabe-element`, `freigabe-entfernen`;
  `freigabe` zeigt Gerät je Operation, den gemischten Inhalt und eine Störung.
  Die letzten eigenen Operationen liegen in `eigene-<gerät>.json`.
- **Nicht erkennbar** (bekannte Grenze): Hält der Server die neuesten Operationen
  eines anderen zurück, merkt das niemand, bis eine spätere Operation sie als
  Vorgänger nennt oder der Absender selbst nachsieht. Ohne zweiten Kanal zwischen
  den Mitgliedern geht das nicht.
- **Gefunden, für B4:** Wer ein Mitglied nicht als Kontakt hat (Einladen geht
  nur mit Kontakt, E-B3-4), kann dessen Operationen nicht prüfen; ab drei
  Personen meldet die Log-Prüfung dann eine Störung, sobald jemand eine solche
  Operation als Vorgänger nennt. Vorschlag: Der Einladende schreibt den
  Fingerabdruck des Neuen in `MitgliedHinzugefuegt` (signiert), die anderen holen
  dessen Bündel vom Server und prüfen es daran. Bei zwei Personen tritt das nicht
  auf.

## Schnittstelle (neu, Entwurf)
Alle Aufrufe brauchen eine Sitzung von einem **freigeschalteten** Gerät; sonst
`permission_denied` wie bisher.

`personen.proto`, Dienst `PersonenDienst`:
- `BuendelVeroeffentlichen(buendel)`: ersetzt das eigene Bündel, nur mit höherer
  Version (`failed_precondition` sonst). Prüft die Konto-ID, nicht die Signatur.
- `BuendelHolen(konto_id)`: `not_found`, wenn es keins gibt.

`geraete.proto`, Dienst `GeraeteDienst` (Erweiterung):
- `GeraeteLogAnhaengen(eintrag)`, `GeraeteLogHolen(ab)` (umgesetzt in B3a, ohne
  `erwartete_nummer`, siehe oben).

`freigaben.proto`, Dienst `FreigabeDienst`:
- `FreigabeAnlegen(freigabe_id, mitglieder, umschlaege, erste_operation)`:
  wiederholbar mit gleicher ID und gleichem Inhalt (Prüfsumme über die Anfrage).
- `FreigabenAuflisten()`: eigene Freigaben mit letzter Log-Nummer; eine Abfrage
  reicht zum Nachsehen, ob es Neues gibt (S7, ohne Push).
- `MitgliedHinzufuegen(freigabe_id, konto_id, umschlag, operation)`.
- `UmschlagAblegen(freigabe_id, umschlag)` (B3b): weiterer Umschlag für ein Mitglied,
  z. B. klassisch nach einer Herabstufung; ersetzt nie einen vorhandenen.
- `UmschlaegeHolen(freigabe_id)`: nur die eigenen.
- `OperationAnhaengen(freigabe_id, operation_id, chiffrat)`: Der Server vergibt die
  nächste Nummer; gleiche `operation_id` gibt die schon vergebene Nummer zurück.
- `OperationenHolen(freigabe_id, ab)`: höchstens 100 je Abruf (wie das Geräte-Log).

Grenzen (ID8): Werte und Begründung unter „B3b im Einzelnen“; maßgeblich ist
[freigaben.proto](../proto/avlreminder/v1/freigaben.proto).

## Daten in Firestore (neu)
| Sammlung | Inhalt |
|---|---|
| `buendel/{konto}` | signiertes Bündel, Version |
| `geraete_log/{konto}/eintraege/{nummer}` | signierte Einträge (E-B3-2) |
| `freigaben/{freigabe}` | Konto-IDs der Mitglieder, letzte Nummer, Prüfsumme der Anlage |
| `freigaben/{freigabe}/umschlaege/{version}_{konto}_{stufe}` | signierter Umschlag, Version, Empfänger, Absender, Stufe |
| `freigaben/{freigabe}/log/{nummer}` | Chiffrat, Absender, `operation_id`, Zeitpunkt |

Umgesetzt in B3b; die Rolle steht nur in den Operationen (der Server braucht sie
nicht), „angenommen“ gibt es nicht (Annehmen ist lokal). Alles davon steht in der
Checkliste zum Zurücksetzen ([b2b-entwurf.md](b2b-entwurf.md), Punkt 2).

## Code
- **`protokoll`:** Bündel und Fingerabdruck (E-B3-1), Geräte-Log, Kontakt, Freigabe,
  Umschlag, Operation, Log-Prüfung, Hybrid Logical Clock, Mischen. Der Server ist
  wie bisher eine Schnittstelle. Das **Verfahren zum Verpacken** ist auch eine:
  X25519 kommt aus Tink und läuft auf der JVM; X-Wing liefert die App (Android 17).
  Die Unit-Tests auf der JVM nehmen für X-Wing ein Testverfahren.
- **`verbindung`:** Adapter für die neuen Dienste.
- **`testclient`:** `kontakt-zeigen`, `kontakt-hinzufuegen`, `freigabe-anlegen`,
  `freigabe-aendern`, `freigaben`, `holen`. Er kann nur klassisch und prüft so den
  Fallback.
- **Server (Go):** Paket `freigabe` und `personen`, Speicher-Erweiterungen in
  `speicher`, Löschen in Konto löschen und `aufraeumen`.
- **App (B3d):** Krypto-Adapter mit X-Wing über Tink und Laufzeitprüfung,
  QR anzeigen und scannen, Einladung annehmen, Hinweis bei klassischer Stufe.

## Tests
- Wie bisher tabellengetrieben, deutsche Namen, zu jeder Erlaubnis ein
  Ablehnungsfall; `// KRITISCH:` für E-B3-1 (Version, X-Wing verschwindet), E-B3-4
  (Umschlag-Signatur, Zusammenhang), E-B3-5 (Herabstufung), E-B3-6 (Lücken,
  getrennte Verläufe).
- **Mischen:** Eigenschaftstest mit zufälligen Reihenfolgen und gleichen Uhren
  (`FreigabeinhaltTest`, 20 zufällige Mengen mit je 25 Reihenfolgen).
- **X-Wing:** Emulator API 37 und API 34 im eigenen CI-Job der App (Frage 5 (b)),
  dazu Testvektoren aus Go (`crypto/hpke`, `MLKEM768X25519`).
- **Cloud-Test** am Ende jedes Schritts mit App-Konto und Zweitkonto bzw.
  Test-Client, nur mit Testinhalten.

## Reihenfolge
1. **B3a – Identität und Kontakte:** Bündel, Fingerabdruck neu (E-B3-1), Geräte-Log
   (E-B3-2), Kontakte im Test-Client (E-B3-3). Server: `PersonenDienst`,
   Geräte-Log.
2. **B3b – Freigaben und Umschläge:** Anlegen, Einladen, Umschläge mit Stufe und
   Herabstufung (E-B3-4, E-B3-5); X-Wing-Adapter in der App und der Emulator-Job.
3. **B3c – Operationen und Konflikte:** Operation, Log-Prüfung, Mischen (E-B3-6,
   E-B3-7); Konto löschen erweitern (E-B3-9).
4. **B3d – App:** QR, Einladung, ein geteilter Reminder (E-B3-8), Nachsehen beim
   Start und periodisch. Beschrieben im App-Repo (design.md 18).
   Aufgeteilt (2026-12-20): **B3d-1** Identität – `Identitaet` in `protokoll` fasst
   Geräte-Log, Bündel und X-Wing-Schlüssel zusammen (einrichten, dieses Gerät sperren,
   Abweichung zur Server-Liste), die App nutzt es beim Einrichten, beim Abmelden, etwa
   täglich und beim Öffnen von „Teilen“, Kontakte per QR-Code; **B3d-2** ein geteilter
   Reminder (2026-12-22, nur App). Drittperson, Herabstufen in der Oberfläche, Austreten, Push und Snapshots
   kommen mit B4.

Jeder Schritt endet mit grüner CI, Deploy und Cloud-Test.

## Bekannte Grenzen (bewusst)
- **Ohne Push** (bis B4) kommen Änderungen erst beim nächsten Nachsehen an.
- **Ohne Snapshots** (bis B4) wächst das Log jeder Freigabe; die Grenzen aus der
  Schnittstelle halten das klein.
- **Niemand kann entfernt werden** und niemand kann gehen (bis B4). Bis dahin gibt
  es nur die Sperre auf Login-Ebene über *Konto löschen*.
- **B3-8:** Wer einen Personenschlüssel erbeutet, liest bis zur Rotation (B4) mit.
- **Metadaten:** Der Server sieht, wer mit wem teilt, wie oft und wie viel (4.2).

## Fragen an Kevin
Beantwortet am 2026-12-18, alle wie empfohlen: Fingerabdruck nur über den
Ed25519-Schlüssel (E-B3-1), Kontakt nur mit Scan in beide Richtungen (E-B3-3),
neue Freigaben erst nach Annehmen sichtbar (E-B3-4), zuerst ein einzelner Reminder
(E-B3-8), Operationen eines gelöschten Kontos bleiben (E-B3-9).

Danach auch die technischen Vorschläge E-B3-2, E-B3-5, E-B3-6 und E-B3-7 bestätigt.
Die Schnittstelle bleibt ein Entwurf; Namen und Grenzen legt der jeweilige
Schritt fest.
