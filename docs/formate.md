# Client-Formate (maßgeblich)

> Stand: 2026-12-19 (B3c: Gerät und gesehene Hinzufügungen in der Operation; B3b: Umschlag v2, Operation; B3a: Fingerabdruck, Bündel, Geräte-Log, Kontaktzeile; zuerst
> 2026-11-02, Etappe B2b, Review-Empfehlung A3). Diese Datei beschreibt
> die Bytes, die nur Clients lesen. Der Server speichert sie, versteht sie aber
> nicht. Code: `client/protokoll`. Proto-Dateien: `proto/avlreminder/inhalt/v1`.

## Regeln
- **Nie still ändern.** Was einmal mit echten Daten geschrieben ist, muss jede
  künftige App-Version lesen können. Ein neues Format bekommt einen neuen
  Zweck-Präfix (`…/v2\n`) und eigene Testvektoren; die alten bleiben.
- **Feste Testvektoren** in [`proto/testvektoren/inhalt.json`](../proto/testvektoren/inhalt.json),
  einmal erzeugt, nie neu erzeugt. `InhaltTestvektorenTest` prüft, dass der Code
  sie liest. Der Erzeuger verweigert das Überschreiben.
- **Zweck-Präfix in den zugehörigen Daten bzw. vor der Signatur.** So passt ein
  Chiffrat oder eine Signatur für das eine nie für das andere.
- Proto-Felder werden nur ergänzt, nie umnummeriert oder umgedeutet (wie bei
  jeder Protobuf-Schnittstelle; `buf breaking` prüft das auch für `inhalt`).

## Bausteine

| Baustein | Verfahren (Tink) | Gespeichert als |
|---|---|---|
| Wiederherstellungsschlüssel | 32 Bytes Zufall, direkt als Schlüssel für XChaCha20-Poly1305 (ohne Tink-Präfix) | nur auf Papier: Crockford-Base32, 52 Zeichen + 4 Prüfzeichen (die ersten 20 Bit von SHA-256 über die 32 Bytes), Vierergruppen mit `-`. Beim Einlesen zählen Groß-/Kleinschreibung, `-` und Leerzeichen nicht; O = 0, I und L = 1 |
| Tresor- und Freigabe-Schlüssel | XChaCha20-Poly1305, Tink-Keyset (Variante TINK: 5 Bytes Präfix mit Schlüssel-ID vor jedem Chiffrat), mehrere Versionen möglich | Tink-Keyset binär (`TinkProtoKeysetFormat`) |
| Personenschlüssel, Entpacken | HPKE (RFC 9180): DHKEM X25519 + HKDF-SHA256, ChaCha20-Poly1305, Variante TINK | Tink-Keyset binär |
| Personenschlüssel, Signieren | Ed25519, Variante TINK | Tink-Keyset binär |

Tink-Konfiguration: `TinkConfig2026`, ausdrücklich je Aufruf (keine globale Registry).

## Schlüssel-Backup (`avlreminder/backup/v2`)
Format v2 seit 2026-11-23 (SE6, [anforderungen.md](anforderungen.md)): Jeder Schlüssel
aus dem Wiederherstellungsschlüssel ist per HKDF mit eigenem Label abgeleitet.
- Klartext: `SchluesselBackup` ([backup.proto](../proto/avlreminder/inhalt/v1/backup.proto)):
  die drei Keysets mit privatem Teil. Feld 4 ist reserviert (war in B3b-1 für den
  X-Wing-Schlüssel gedacht, nie gefüllt); der liegt jetzt eigens auf dem Server
  (siehe „X-Wing-Schlüssel“).
- Backup-Schlüssel: HKDF-SHA256(Wiederherstellungsschlüssel, Salz leer, info
  `"avlreminder/backupschluessel/v2"`, 32 Bytes).
- Verschlüsselt: XChaCha20-Poly1305 mit dem Backup-Schlüssel.
  Chiffrat = 24 Bytes Nonce ‖ Chiffretext ‖ 16 Bytes Tag (kein Tink-Präfix).
- Zugehörige Daten: `"avlreminder/backup/v2\n" + konto_id` (UTF-8). Ein Backup passt
  so nur zu seinem Konto.
- Ein Versionsbyte gibt es nicht: Beim Lesen entscheidet die Authentifizierung, welches
  Format passt (erst v2, dann v1). Mischformen (v1-Schlüssel mit v2-Daten und umgekehrt)
  gehen nicht auf.
- Testvektoren: [backup-v2.json](../proto/testvektoren/backup-v2.json), derselbe
  Schlüsselbund wie das v1-Backup in [inhalt.json](../proto/testvektoren/inhalt.json);
  geprüft in `BackupV2TestvektorenTest`, die Ableitung dort unabhängig von Tink.

**Altes Format v1** (`avlreminder/backup/v1`, bis 2026-11-23 geschrieben): der
Wiederherstellungsschlüssel direkt als XChaCha20-Poly1305-Schlüssel, zugehörige Daten
`"avlreminder/backup/v1\n" + konto_id`. Wird nur noch gelesen, damit Kevins Backup aus
dem Eigenbetrieb aufgeht; der Rückfall fällt zu Beginn der Sicherheitsphase weg
(Checkliste in [b2b-entwurf.md](b2b-entwurf.md)).
- Auf dem Server: `SchluesselDienst` ([schluessel.proto](../proto/avlreminder/v1/schluessel.proto)),
  höchstens 16 KiB, mit Version, dazu der öffentliche Freischaltschlüssel.

## Freischaltung mit dem Wiederherstellungsschlüssel (`avlreminder/freischalten/v1`)
Begründung: E-B2b-13 in [b2b-entwurf.md](b2b-entwurf.md).
- Freischaltschlüssel: Ed25519, Seed = HKDF-SHA256(Wiederherstellungsschlüssel,
  Salz leer, info `"avlreminder/freischaltschluessel/v1"`, 32 Bytes). Der öffentliche
  Teil (32 Bytes) geht mit jedem `BackupSpeichern` an den Server.
- Signiert wird `"avlreminder/freischalten/v1\n" + geraet_id` (UTF-8);
  `MitWiederherstellungFreischalten` prüft gegen den Schlüssel am Backup.
- Testvektoren: [freischaltung.json](../proto/testvektoren/freischaltung.json),
  geprüft in Go (`internal/freischaltung`) und Kotlin (`FreischaltungTest`).

## Datensicherung (`avlreminder/datensicherung/v1`)
- Klartext: `Datensicherung` ([datensicherung.proto](../proto/avlreminder/inhalt/v1/datensicherung.proto)):
  `zaehler`, `erstellt_unix`, `geraet_id`, `schema_version`, `nutzlast`.
- Verschlüsselt: mit dem Tresorschlüssel (Keyset, also mit Tink-Präfix der
  Schlüsselversion). Nach einem Schlüsselwechsel lassen sich alte Sicherungen mit
  dem erweiterten Keyset weiter öffnen.
- Zugehörige Daten: `"avlreminder/datensicherung/v1\n" + konto_id` (UTF-8).
- `zaehler` steigt mit jeder Sicherung des Kontos. Ein Gerät merkt sich den höchsten
  Wert und lehnt kleinere ab (Schutz gegen eine zurückgehaltene ältere Fassung).
- `nutzlast`: für dieses Format undurchsichtig. Die App legt dort ihre Room-Datenbank
  ab (gzip); deren Format beschreibt das App-Repo, Version in `schema_version`.
- Auf dem Server höchstens 8 MiB Chiffrat (`DatensicherungDienst`).

## X-Wing-Schlüssel (`avlreminder/xwingschluessel/v1`, B3b-2)
Begründung: Weg A in [b3-entwurf.md](b3-entwurf.md).
- Klartext: das private X-Wing-Keyset der Person (Tink, `TinkProtoKeysetFormat` mit
  geheimem Teil). Erzeugt nur die App ab Android 17.
- Verschlüsselt: mit dem Tresorschlüssel wie die Datensicherung (Keyset, mit
  Tink-Präfix der Schlüsselversion).
- Zugehörige Daten: `"avlreminder/xwingschluessel/v1\n" + konto_id` (UTF-8).
- Auf dem Server: `SchluesselDienst.XwingSchluesselAblegen` / `XwingSchluesselHolen`,
  höchstens 4 KiB, je Konto nur einmal beschreibbar.

## Diagnose-Sendung (`avlreminder/diagnose/v1`, unverschlüsselt)
Entwurf und Begründung: [diagnose-entwurf.md](diagnose-entwurf.md). Lesen nur Kevin
und Claude (`werkzeuge/diagnose-holen.sh`); der Server prüft nur Größe und gzip-Kopf.
Gespeichert wird höchstens 14 Tage, darum gilt „Nie still ändern“ hier nur für
die Formatkennung: Ein neues Format bekommt `…/v2`.
- gzip-Datei, darin JSON-Zeilen (UTF-8, eine Zeile je Objekt), höchstens 256 KiB
  komprimiert (`DiagnoseDienst`, [diagnose.proto](../proto/avlreminder/v1/diagnose.proto)).
- Erste Zeile, der Kopf: `"art":"kopf"`, `"format":"avlreminder/diagnose/v1"`,
  `app` (Version und Build), `variante`, `android` (API-Stufe), `modell`, `schema`
  (Datenbank), `anlass` (`knopf` oder `absturz`).
- Jede weitere Zeile ein Ereignis: `zeit` (RFC 3339, UTC, Millisekunden), `stufe`
  (`DEBUG`, `INFO`, `WARN`, `ERROR`), `bereich` und `ereignis` (feste Namen aus
  Aufzählungen der App), optional `felder` (Werte nur Zahl, Wahrheitswert oder
  Name aus einer Aufzählung) und `ausnahme` (`klasse`, `stapel` als Liste von
  Zeilen, **ohne Meldungstext**).
- **Keine freien Zeichenketten** (E-D-1): Was nicht in eine Aufzählung passt, kommt
  nicht in die Sendung.

```json
{"art":"kopf","format":"avlreminder/diagnose/v1","app":"1.8.0 (42)","variante":"cloud","android":35,"modell":"Pixel 8","schema":7,"anlass":"knopf"}
{"zeit":"2026-11-04T09:12:03.120Z","stufe":"WARN","bereich":"sicherung","ereignis":"hochladen_fehlgeschlagen","felder":{"versuch":3,"code":"unavailable"}}
```

## Umschlag (`avlreminder/umschlag/v2`, B3b)
- Ein Freigabe-Schlüssel (Tink-Keyset binär mit geheimem Teil, ein Schlüssel
  XChaCha20-Poly1305), mit HPKE für ein öffentliches Keyset aus dem Bündel des
  Empfängers verschlüsselt: X-Wing bei Stufe `xwing`, X25519 bei `klassisch`.
- Kontext-Info von HPKE (bindet an Freigabe, Version und Empfänger, Review A4):
  `"avlreminder/umschlag/v2\n" + freigabe_id + "\n" + schluessel_version (dezimal)
  + "\n" + empfaenger`. Ein Umschlag für Anna in Freigabe 1 lässt sich so weder für
  Ben noch in Freigabe 2 entpacken.
- Das Chiffrat steht in `UmschlagInhalt` ([signiert.proto](../proto/avlreminder/v1/signiert.proto))
  mit Freigabe-ID, Version, Empfänger, Absender und Stufe; signiert mit dem
  Personenschlüssel des Absenders (Präfix `umschlaginhalt/v1`). Der Empfänger prüft
  die Signatur mit dem Bündel des Absenders und dass der Absender laut Log Mitglied
  ist.
- `avlreminder/umschlag/v1` (ohne Bindung) gab es nur vorbereitet; nichts damit
  ist gespeichert.

## Operation (`avlreminder/operation/v1`, B3b)
- `OperationInhalt` ([operation.proto](../proto/avlreminder/inhalt/v1/operation.proto))
  wird zuerst signiert (Personenschlüssel des Absenders, Präfix `operation/v1`) und
  als `SignierteOperation` dann mit dem Freigabe-Schlüssel verschlüsselt (Tink AEAD,
  mit Tink-Präfix).
- Associated Data: `"avlreminder/operationchiffrat/v1\n" + freigabe_id + "\n" +
  schluessel_version (dezimal)`.
- Größe: höchstens 16 KiB Chiffrat (Server und Client).
- Beim Lesen prüft der Client: entschlüsselt mit der Version aus dem Umschlag;
  `operation_id` und Absender wie beim Server angegeben; `freigabe_id` passt;
  Signatur mit dem Bündel des Absenders; der Absender ist zu diesem Zeitpunkt
  Mitglied. Ab B3c prüft er das Log als Ganzes: Nummer je Absender und `geraet`
  ab 1 ohne Lücke, Vorgänger weiter vorn im Log (leer nur bei der ersten), nicht
  vor der vorigen Operation desselben Geräts, die eigene zuletzt angenommene
  Operation vorhanden ([b3-entwurf.md](b3-entwurf.md), „B3c im Einzelnen“). Ab B3e
  außerdem: Das Log reicht mindestens so weit wie beim letzten Lesen, und Mitglied ist
  nur, wen die Person erwartet ([b3e-entwurf.md](b3e-entwurf.md), E-B3e-6).
- `geraet` (ab B3c): Geräte-ID des schreibenden Geräts; leer bei Operationen aus
  B3b, die je Konto zählen. `ElementEntfernt.hinzufuegungen` (ab B3c): die
  `operation_id` der Hinzufügungen, die das Entfernen wegnimmt.
- Mischen: `FeldGesetzt` nach Uhr (Millisekunden, Zähler), dann Konto-ID,
  `operation_id`, Stelle in der Operation; `EigenesFeldGesetzt` (B3e) ebenso, aber je
  Pfad und Absender, sodass jedes Mitglied seinen eigenen Wert hat; Listen als Menge, ein Element hat den
  Wert der jüngsten Hinzufügung, die kein Entfernen nennt.
- Die erste Operation (Nummer 1 im Log) enthält genau `Angelegt` mit Stufe und
  Mitgliedern; nur sie darf `Angelegt` enthalten. Regeln zu Herabstufung und
  Zustimmung: [b3-entwurf.md](b3-entwurf.md), E-B3-5.

## Werte eines geteilten Reminders (B3e)
Pfade, Listen und Werte in den Operationen, die die App für einen Reminder schreibt. Für
`protokoll` und den Server sind es nur Bytes. Beispiele für jeden Wert:
[geteilte-werte.json](../proto/testvektoren/geteilte-werte.json), geprüft im Test der App
(`ShareVectorsTest`).
- Jeder Wert ist JSON in UTF-8 mit `v` = 1. Einen Wert mit anderem `v`, einen kaputten oder
  einen mit unsinnigen Angaben (Jahr außerhalb 2000–2200) überspringt der Leser einzeln.
  Leere Bytes heißen „nicht (mehr) gesetzt“.
- **Termin** als Teil eines Pfads: `2026-12-22/2` (geplanter Tag und die wievielte Uhrzeit)
  oder `runde/3` (einmalig oder Frist, zum dritten Mal angesetzt), nur in genau dieser
  Schreibweise.

| Pfad | Art | Wert |
|---|---|---|
| `titel`, `warum` | `FeldGesetzt` | `text`, höchstens 200 und 2000 Zeichen; leer bei `warum` = keins |
| `takt` | `FeldGesetzt` | `art` mit den Angaben dazu, `runde` oder `offen` |
| `punkte` | Liste, Element-ID = Kennung des Punkts | `text`, `pos` ab 0 |
| `erledigt/<termin>` | `EigenesFeldGesetzt` | `am` (UTC), `wie` = `fertig` oder `minimum` |
| `haken/<termin>/<punkt>` | `EigenesFeldGesetzt` | `am` (UTC) |

- **`takt`:** `taeglich` (`zeiten`), `wochentage` (`zeiten`, `tage` 1 = Montag bis 7),
  `einmal` (`am`), `nach_erledigung` (`tage`, `zeit`, `ab`), `frist` (`bis`, `tage`, `von`,
  `ende`, `alle` in Minuten). Uhrzeiten sind Ortszeit ohne Zone.
- `runde` steht nur bei `einmal` und `frist`. Bei den anderen nennt `offen` den Termin, der
  beim Senden offen war. Er zählt nur beim Annehmen: Die Person beginnt mit ihm und nicht
  mit einem, der vor dem Teilen schon erledigt war (E-B3e-5).

## Signatur
- Ed25519 über `präfix + daten`; Präfixe: `"avlreminder/personenbuendel/v1\n"` und
  `"avlreminder/geraetelog/v1\n"` (B3a), `"avlreminder/umschlaginhalt/v1\n"` und
  `"avlreminder/operation/v1\n"` (B3b).
  `"avlreminder/kontakt/v1\n"` ist entfallen (2026-12-18): Der QR-Code ist nicht
  signiert (E-B3-3).
- Signatur mit Tink-Präfix (5 Bytes, Schlüssel-ID) vor den 64 Bytes Ed25519.

## Fingerabdruck des Personenschlüssels (E-B3-1)
SHA-256 über `"avlreminder/fingerabdruck/v1\n"` und den rohen öffentlichen
Ed25519-Schlüssel (32 Bytes, ohne Tink-Keyset); die ersten 16 Bytes als
Crockford-Base32 (26 Zeichen, die 2 Füllbits am Ende 0) in Vierergruppen. Nur über
den Prüfschlüssel, damit ein neuer Schlüssel zum Verpacken (X-Wing) ihn nicht ändert.

Bis 2026-12-18 ging er über beide öffentlichen Keysets mit Längen davor. Der
Fingerabdruck wird nirgends gespeichert, nur angezeigt; darum steht in den
Testvektoren (`inhalt.json`, `backup-v2.json`) seit dem der neue Wert, die
Schlüssel selbst sind unverändert.

## Personenbündel und Geräte-Log (B3a, signiert)
Beide liegen auf dem Server, signiert mit dem Personenschlüssel
([signiert.proto](../proto/avlreminder/v1/signiert.proto)). Signiert werden die Bytes
von `inhalt`, so wie sie übertragen werden; beim Prüfen wird nichts neu serialisiert.
- **Bündel** (`BuendelInhalt`, Präfix `personenbuendel/v1`): Konto-ID, Version (ab 1),
  öffentliches Ed25519-Keyset (`pruefen`), öffentliches HPKE-Keyset mit X25519
  (`verpacken_klassisch`), optional X-Wing (`verpacken_xwing`, ab B3b). Jedes Keyset
  enthält genau einen Schlüssel; das HPKE-Keyset hat die Parameter aus „Bausteine“.
  Gültig nur, wenn der Fingerabdruck über `pruefen` zum gescannten passt.
- **Geräte-Log** (`GeraeteLogInhalt`, Präfix `geraetelog/v1`): Konto-ID, Nummer (ab 1,
  lückenlos), `vorgaenger` = SHA-256 über die `inhalt`-Bytes des vorigen Eintrags
  (leer bei 1), Geräte-ID (32 Hex-Zeichen, aus dem Geräteschlüssel abgeleitet und
  damit dessen Fingerabdruck), Art (freigeschaltet/gesperrt), `kann_xwing`. Ein
  Gerät merkt sich Nummer und Hash des zuletzt gesehenen Eintrags und nimmt nur ein
  Log an, das ihn fortsetzt.

## Kontaktzeile (QR-Code, E-B3-3)
`avlr-kontakt:1:<konto-id>:<fingerabdruck>`: Formatversion 1, Konto-ID (32 Zeichen
`0-9a-f`), Fingerabdruck ohne Bindestriche (26 Zeichen). Nicht signiert.

## Gerätenachrichten
Was ein Gerät mit seinem Geräteschlüssel signiert, prüft der Server; das steht in
[anmeldung.proto](../proto/avlreminder/v1/anmeldung.proto) mit eigenen gemeinsamen
Testvektoren für Kotlin und Go (`proto/testvektoren/geraetenachrichten.json`).
