# Entwurf B3e: Format und Vertrauensregeln des Teilens

> Stand: 2026-12-22. **Bestätigt** (Kevin: „Ja, anfangen“; F1–F4 wie empfohlen).
> **B3e-1 bis B3e-3 sind gebaut** (siehe „Umsetzung“), auf dem S24 installiert am
> 2026-12-23 und dort mit dem Zweitkonto getestet (K50–K55 bestanden). Grundlage: Review-Lauf 12
> (`.review/runs/2026-12-22.md`, B-E4, B-E5, B-E7) und Kevins Antwort vom 2026-12-22
> („Alle Fragen nach Vorschlag“). Entschieden ist damit: das Format ändern, die
> Vertrauensregeln nach `protokoll` holen, der verschobene Termin (E-B3e-3, Regel 2) und
> der gemeinsame Test für Server und Attrappen. **[F]** = war eine Frage, jetzt wie empfohlen entschieden.
> Ergänzt [b3-entwurf.md](b3-entwurf.md) und design.md 18 der App.

## Ziel
Beide Handys kommen auch dann zum selben Stand, wenn zwei Personen fast gleichzeitig
etwas tun, wenn das Netz mitten im Abgleich abbricht oder wenn sich die Uhrzeit ändert.
Und ob man dem Server glauben darf, entscheidet eine Stelle, die App und Test-Client
gemeinsam nutzen.

**Warum jetzt:** Die App mit dem Teilen ist noch auf keinem Handy installiert, es gibt also
keine Freigaben mit Remindern. Danach bräuchte jede Änderung am Format eine Migration auf
zwei Handys zugleich.

**Der Server ändert sich nicht.** Er sieht nur Chiffrate. Es braucht keinen Deploy und
kostet nichts.

## Was heute schiefgeht
| Beispiel | Ursache | Lösung |
|---|---|---|
| Kevin und Anna haben beide erledigt. Kevin nimmt zurück, und auch Annas Erledigt ist weg | ein Feld je Termin für beide | E-B3e-1 |
| Der Termin um 18:00 steht an, Kevin ändert auf 18:30. Anna erledigt um 17:55, bei Kevin klingelt es trotzdem | der Termin heißt nach seiner Uhrzeit | E-B3e-2 |
| Eine Frist wird verschoben und wieder zurückverschoben und gilt drüben sofort als erledigt | wie oben | E-B3e-2 |
| Kevin hat auf morgen verschoben, Anna erledigt morgen, bei Kevin klingelt es | nur genau derselbe Termin zählt | E-B3e-3 |
| Das Netz bricht nach dem Senden ab, danach nimmt Kevin zurück. Anna erfährt es nie | ob etwas angekommen ist, weiß nur die verlorene Antwort | E-B3e-4 |
| Beim ersten Teilen sieht Anna, wann Kevin in den letzten 60 Tagen erledigt hat | alles Bekannte wird gesendet | E-B3e-5 |
| Lässt der Server etwas weg, merkt es die App nach einem unvollständigen Abgleich nicht | der gemerkte Stand wird auf 0 gesetzt | E-B3e-6 |
| Annas neues Handy kann kein X-Wing. Teilen geht nicht mehr, und die Meldung beschuldigt den Server | ein Fehler für zwei verschiedene Fälle | E-B3e-7 |
| Der Abgleich scheitert seit Tagen, am Reminder steht nichts | nur in den Cloud-Einstellungen sichtbar | E-B3e-8 |

## Entscheidungen

### E-B3e-1: Jede Person schreibt nur ihr eigenes „Erledigt“
Neue Änderungsart in `operation.proto`: **`EigenesFeldGesetzt(pfad, wert)`**. Beim Mischen
hat jedes Mitglied unter demselben Pfad seinen eigenen Wert, und zwar unter dem Absender,
den die Signatur belegt. Niemand kann den Wert einer anderen Person überschreiben, auch
nicht absichtlich. Ein Pfad wie `erledigt/<termin>/<konto>` könnte das nicht: Dort
müsste jeder Leser selbst prüfen, ob Pfad und Absender zusammenpassen.

- `erledigt/<termin>`: eigenes Feld, Wert wie heute (wann, ob Minimum), leer =
  zurückgenommen.
- `haken/<termin>/<punkt>`: eigenes Feld statt der Liste `punkte/<termin>`. Ein Punkt ist
  erledigt, wenn ihn mindestens eine Person abgehakt hat.
- Titel, *Warum*, Takt und die Liste der Punkte bleiben gemeinsam (die spätere Änderung
  gilt).

**Folgen:**
- Nimmt Kevin zurück und Anna hatte auch erledigt, ist der Termin bei Kevin nach dem
  nächsten Abgleich wieder zu, jetzt als „erledigt von Anna“.
- **[F1]** Einen Haken nimmt nur zurück, wer ihn gesetzt hat; bei der anderen Person steht
  „von Anna abgehakt“. *Empfehlung: ja*, wie beim ganzen Termin (18.2). Dafür merkt sich
  die App am Haken, von wem er ist.
- Schließen beide zusammen eine Checkliste, hat die Person erledigt, die den letzten Punkt
  abgehakt hat. Heute gilt sie bei beiden als „von der anderen erledigt“, und niemand
  kann sie zurücknehmen.

### E-B3e-2: Ein Termin heißt nach Tag und Platz, nicht nach Uhrzeit
| Takt | Name | Beispiel |
|---|---|---|
| Täglich, Wochentage, *Nach Erledigung* | geplanter Tag und die wievielte Uhrzeit | `2026-12-22/1` |
| Einmal, Frist | Runde | `runde/3` |

- Eine neue Uhrzeit ändert den Namen nicht mehr. Bei mehreren Uhrzeiten am Tag zählt der
  Platz: 08:00 ist 1, 18:00 ist 2.
- Die **Runde** steht im Takt. Sie bleibt, solange der Termin offen ist, auch beim
  Verschieben. Sie steigt um eins, wenn jemand einen einmaligen Termin oder eine Frist
  neu ansetzt, die schon erledigt, ausgelassen oder verpasst ist.
- Der Name steht am Termin in der Datenbank (`occurrence.termin`). So behält ein alter
  Termin seinen Namen, auch wenn sich der Takt danach ändert.

**Bewusste Grenze:** Fügt jemand bei mehreren Uhrzeiten eine davor ein, während eine
spätere schon vorab erledigt ist, passt der Platz an diesem Tag nicht. Eine eigene
Kennung je Uhrzeit würde das lösen, bräuchte sie aber im Formular und im Modell der App.
Das lohnt sich für den seltenen Fall nicht.

**Bleibt wie heute:** Wer nach dem Erledigen die Uhrzeit auf später am selben Tag ändert,
bekommt den Termin noch einmal. Geteilt gilt das für beide, außer die andere Person hat an
dem Tag selbst erledigt.

### E-B3e-3: Welches Erledigt der anderen Person meinen Termin schließt
Mein offener Termin schließt sich, wenn eine dieser Regeln passt:
1. **Gleicher Name.**
2. **Meiner ist verschoben** (entschieden 2026-12-22): Das Erledigt gehört zu einem
   späteren Tag, höchstens dem, auf den ich verschoben habe. Beispiel: Meiner vom 22.
   steht auf dem 23., Anna erledigt den vom 23.
3. **Ihrer war verschoben [F2]:** Das Erledigt gehört zu einem früheren Tag, kam aber,
   als meiner schon fällig war. Beispiel: Anna holt den vom 22. am 23. um 19:00 nach, und
   meiner vom 23. klingelt seit 18:00. *Empfehlung: ja*, es ist derselbe Fall von der
   anderen Seite. Auf Annas Handy zählt der 23. dann auch als vorbei.

Regel 2 und 3 gelten nur bei einer Uhrzeit am Tag. *Nach Erledigung* behält seine eigene
Regel (`Shared.closing`: Zeitpunkt des Erledigens plus Abstand), und Zeiten in der
Zukunft zählen weiterhin erst, wenn sie da sind.

### E-B3e-4: Was gesendet ist, sagt das Log
Die App vergleicht weiter Zustände statt eine Warteschlange zu führen (18.3). Neu ist,
wann etwas als gesendet gilt: wenn es als **eigene Operation im Log** steht, und nicht erst,
wenn die Antwort des Servers ankam.

- Vor dem Senden liest der Abgleich das Log. Eigene Änderungen, die nach dem zuletzt
  gelesenen Stand dazukamen, gehören zu dem, worauf sich beide geeinigt haben
  (`share.base`). Danach wird nur gesendet, was davon noch abweicht.
- Das deckt drei Fälle ab: verlorene Antwort, Abbruch zwischen zwei Operationen (mehr als
  8 KiB) und Zurücknehmen direkt danach.
- **KRITISCH:** Nach dem Einspielen einer älteren Sicherung zählen eigene spätere
  Operationen einmalig nicht so. Sonst hielte das Handy alles, was es nicht mehr kennt,
  für zurückgenommen und meldete das der anderen Person. Eine Markierung an der Freigabe
  setzt das Wiederherstellen selbst.

**Nicht gelöst:** Wer offline etwas ändert und erst Tage später sendet, überschreibt eine
neuere Änderung am selben Feld, weil der Zeitpunkt des Sendens zählt. Für Titel und Takt
zu zweit reicht das; design.md 18.2 sagt künftig „die später gesendete“.

### E-B3e-5: Beim ersten Teilen geht keine Vergangenheit mit [F3]
Gesendet werden Texte, Takt, Punkte und der offene Termin mit seinen Haken, aber keine
früheren Erledigungen. *Empfehlung: ja.* Wann du in den letzten 60 Tagen erledigt hast,
geht die andere Person nichts an, und die Rückfrage vor dem Teilen erwähnt es nicht.

### E-B3e-6: Vertrauensregeln liegen in `protokoll`
Heute prüft App-Code, was ein falscher Server versuchen könnte. Der Test-Client prüft
anders oder gar nicht. Künftig macht es `Freigaben.oeffnen` für beide:
- **Rückschritt:** Die höchste gesehene Nummer merkt sich `protokoll` selbst, neben der
  letzten eigenen Operation (`EigeneOperationenAblage`). Sie steigt nur. Kommt weniger,
  ist das Log gestört. Die App kann das nicht mehr versehentlich abschalten; „noch nicht
  alles übernommen“ bekommt dort ein eigenes Feld.
- **Mitglieder:** Wer eine Freigabe öffnet, nennt die erwarteten Personen. Steht im
  signierten Log eine andere, ist das Log gestört, bei jedem Abgleich und nicht nur bei der
  Einladung. Mit B4 (dritte Person) wird daraus eine Rückfrage.
- **Einladung:** nur von einem gescannten Kontakt und nur für genau uns zwei. Das wandert
  unverändert aus `CloudShares.invited` hierher. Löscht die einladende Person vor dem
  Annehmen ihr Konto, verschwindet die Einladung.
- **Stufe:** Welche Verschlüsselung beide können, entscheidet `protokoll`.

Der Riegel dazu: ein Test in der App, der verbietet, dass `CloudShares` Mitglieder,
Nummern und Stufen selbst vergleicht. Für `protokoll` gibt es seit 2026-12-22 schon
`ImportregelTest` (kein Netz, kein Android, keine Dateien).

### E-B3e-7: Kontakt ohne X-Wing
Hat ein Kontakt ein neues, gültig signiertes Bündel ohne X-Wing-Schlüssel, ist das kein
Fehler des Servers, denn fälschen kann der es nicht. Meist hat die Person ein älteres Handy.
Dafür gibt es einen eigenen Fehler `KontaktOhneXwing`, und die App fragt nach:

> Annas Handy kann den Schutz gegen künftige Quantencomputer nicht. Neu geteilte Reminder
> sind dann nur klassisch verschlüsselt. Trotzdem teilen?

- **KRITISCH:** Ohne Zustimmung gilt weiter das bekannte Bündel. Ein älteres oder anderes
  Bündel gleicher Version bleibt ein Rückschritt und wird abgelehnt.
- Laufende Freigaben mit X-Wing kann das neue Handy nicht öffnen. Die App sagt das und
  bietet an, den Reminder neu zu teilen.

### E-B3e-8: Ein hängender Abgleich ist am Reminder sichtbar [F4]
Die Freigabe merkt sich, wann der letzte Abgleich gelang. Ist das länger als einen Tag her,
steht es am Reminder, mit dem Grund, wenn die App ihn kennt: „Seit Montag nicht
abgeglichen: Dieses Gerät ist gesperrt.“ Eine ungültige Freigabe hält die anderen nicht
mehr auf. *Empfehlung: ein Tag*, ohne Benachrichtigung. Kürzer meldete es jeden Flugmodus.

### E-B3e-9: Ein Test für Server und Attrappen
- **Eine Attrappe statt zwei:** Die Freigaben-Attrappe wird Teil von `protokoll`
  (`testFixtures`), App und Backend nutzen dieselbe. Sie kann „angekommen, aber die
  Antwort ging verloren“, daran fehlte es bisher.
- **Vertrag:** `proto/testvektoren/freigabendienst.json` beschreibt Abläufe mit erwartetem
  Ergebnis, etwa „zweimal dieselbe Operation“, „fremde Freigabe“, „Mitglied löscht sein
  Konto“. Der Go-Test spielt sie gegen den echten Dienst, der Kotlin-Test gegen die
  Attrappe. Weicht eine Seite ab, wird sie rot.
- **Feste Werte:** `proto/testvektoren/geteilte-werte.json` mit Beispielen für jeden
  geteilten Wert, beschrieben in [formate.md](formate.md). Der Test der App liest sie.

## Umsetzung
Drei Schritte, jeder mit grüner CI. Installiert wird erst danach, zusammen mit K50–K55.

1. **B3e-1 Backend (gebaut 2026-12-22):** `EigenesFeldGesetzt` und das Mischen, Rückschritt und Mitglieder in
   `oeffnen`, `KontaktOhneXwing`, gemeinsame Attrappe, Vertragstest. Der Test-Client zieht
   mit.
2. **B3e-2 App, Regeln und Daten (gebaut 2026-12-23):** Terminname, die drei Regeln, Haken je Person. Schema 15:
   `occurrence.termin`, `item_done.byOther`, an `share` der letzte gelungene Abgleich,
   „unvollständig“ und „aus Sicherung“. Nur neue Spalten, mit `MigrationTest`. Bestehende
   Reminder ändern sich nicht.
3. **B3e-3 App, Abgleich (gebaut 2026-12-23):** `ShareCodec` mit festen Werten, Gesendetes aus dem Log, erstes
   Teilen ohne Vergangenheit, Hinweise am Reminder, Dialog zu X-Wing.

**Tests**, zusätzlich zum Üblichen:
- Zwei Handys, zufällige Reihenfolge aus Erledigen, Zurücknehmen, Haken, Takt ändern,
  Netzabbruch vor und nach der Wirkung: Am Ende steht auf beiden dasselbe. Mit festem
  Startwert, damit ein roter Lauf wiederholbar ist.
- Je Zeile aus „Was heute schiefgeht“ ein Test, der ohne die Änderung rot ist, und ein
  Mutant in `tools/mutate.py`.
- Ablehnungsfälle zu E-B3e-6 und E-B3e-7: weniger Operationen als gesehen, auch nach einem
  unvollständigen Abgleich; dritte Person im Log; Bündel ohne X-Wing ohne Zustimmung.

## Nicht in B3e
- Dritte Person, Verlassen, Rotation, Push, Snapshots: B4.
- Nur neue Operationen holen statt des ganzen Logs und die Kostengrenze beim Holen (B-E8):
  eigener Schritt, braucht einen Deploy.
- Ein gesperrtes Gerät, das sich selbst wieder einträgt: vor B4 klären.
- Zwei eigene Geräte mit demselben Konto (design.md 18.7).

### Was in B3e-1 anders wurde als oben beschrieben
- `oeffnen` und `aendern` verlangen die erwarteten Mitglieder als Parameter ohne
  Vorgabewert. `null` heißt „nicht prüfen“ und steht nur im Test-Client, der die
  Mitglieder anzeigt und dritte Personen aufnehmen kann.
- Für die höchste gesehene Nummer zählen nur lesbare Operationen. Sonst könnte der Server
  eine Operation durch Müll ersetzen. Aus einem gestörten Log merkt sich das Gerät nichts.
- Die App nutzt die neuen Prüfungen schon (`einladung`, `besteStufe`, erwartete Person) und
  meldet einen Kontakt ohne X-Wing richtig. Die Rückfrage mit Zustimmung kommt mit B3e-3;
  bis dahin lässt sich mit dieser Person nicht neu teilen. Im Test-Client:
  `kontakt-aktualisieren <konto-id> --ohne-xwing`.
- Test-Client: `freigabe-eigenes <id> <pfad> [<text>]` setzt ein eigenes Feld.
- `geteilte-werte.json` (E-B3e-9) entsteht mit B3e-3, wenn die App die neuen Werte schreibt.

### Was in B3e-2 anders wurde als oben beschrieben
- `ShareCodec` schreibt schon jetzt die eigenen Felder `erledigt/…` und `haken/…`. Die Regeln
  unterscheiden eigene und fremde Haken, mit der alten gemeinsamen Liste ginge das nicht.
  Die festen Werte (`geteilte-werte.json`) bleiben bei B3e-3.
- Die Runde steht im Takt als `runde`. In der App ist sie kein Feld am Reminder, sondern
  ergibt sich aus dem Namen des offenen oder letzten Termins.
- *Nach Erledigung*, das am selben geplanten Tag noch einmal kommt, heißt `…/2`. Sonst gälte
  der zweite Termin als schon erledigt.
- Setzt eine Person neu an und verschiebt die andere gleichzeitig die alte Runde, gilt die
  höhere Runde, und der Takt wird noch einmal gesendet.
- Ein offener Termin von vor Schema 15 bekommt seinen Namen beim ersten Abgleich, ältere
  erledigte bleiben ohne Namen und werden nicht verglichen.
- `syncedAt` ist nur auf die Stunde genau, sonst löste jeder Abgleich das nächste Backup aus.
- Der Test mit zufälliger Reihenfolge fand einen Fehler, den kein Beispiel zeigte: Nahm jemand
  Runde 2 und dann Runde 1 zurück, blieb Runde 2 für die andere Person erledigt.
- Für B3e-3 (E-B3e-4) bleibt ein Fall: Wird die Uhrzeit auf eine schon vergangene gelegt, fällt
  der heutige Termin weg. Nimmt jemand danach sein Erledigt zurück, erfährt es die andere Person
  nicht.
- Ebenfalls für B3e-3 (E-B3e-5): Wer den heutigen Termin schon erledigt hat und dann erst teilt,
  schickt dieses Erledigt künftig nicht mit. Die andere Person darf dann nicht mit heute
  beginnen, sondern mit dem offenen Termin. Der Name des offenen Termins muss also mit.

### Was in B3e-3 anders wurde als oben beschrieben
- Als gesendet zählen nur eigene Operationen **dieses Geräts** (`geraet`), nicht die des
  ganzen Kontos. Was ein zweites eigenes Handy erledigt, hielte die App sonst für
  zurückgenommen.
- Die Markierung „aus Sicherung“ endet schon mit dem ersten Blick ins Log, nicht erst nach dem
  ersten gelungenen Abgleich. Bricht das Senden danach ab, zählt das Log schon wieder.
- Der Takt nennt mit `offen` den offenen Termin; nur wer annimmt, wertet es aus. Damit ist der
  Fall „heute schon erledigt, dann geteilt“ gelöst.
- Der Fall „zurückgenommen und auf eine vergangene Uhrzeit gelegt“ braucht das Log nicht. Seit
  die Namen fest sind, fehlt ein jüngerer Termin nur noch, wenn er zurückgenommen wurde. Bei der
  anderen Person ist er dann wieder offen, zur alten Uhrzeit.
- Neuer Fehler in `protokoll`: `GeraetOhneXwing` für einen echten Umschlag, den dieses Gerät
  nicht öffnen kann. So beschuldigt auch das neue Handy nicht den Server.
- *Neu teilen* legt eine neue Freigabe an. Die andere Person hat den Reminder danach zweimal
  und löscht den bisherigen; der Text sagt das. Eine Verknüpfung mit dem alten Reminder lohnt
  sich für den seltenen Fall nicht.
- Vor dem Senden kommt eine Anfrage mehr als bisher dazu (Log lesen). Beim Abgleich ohne Neues
  bleibt es bei einer.

## Fragen an Kevin (am 2026-12-22 alle wie empfohlen entschieden)
1. **[F1]** Einen Haken nimmt nur zurück, wer ihn gesetzt hat? *Empfehlung: ja.*
2. **[F2]** Holt Anna einen verschobenen Termin nach, während meiner schon klingelt, ist
   meiner auch erledigt? *Empfehlung: ja.*
3. **[F3]** Beim ersten Teilen keine früheren Erledigungen mitschicken? *Empfehlung: ja.*
4. **[F4]** Hinweis am Reminder, wenn der Abgleich seit einem Tag nicht gelingt?
   *Empfehlung: ja, ohne Benachrichtigung.*
