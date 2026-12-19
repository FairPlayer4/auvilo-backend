# Verzeichnis der Verarbeitungstätigkeiten (Art. 30 DSGVO)

Entwurf, Stand 2026-11-14. Umfasst das Backend (GCP-Projekt `avlreminder-exp-1ef2`,
Region `europe-west1`). Was die App nur auf dem Gerät verarbeitet, ist keine
Verarbeitung des Betreibers und steht hier nicht; es gehört in die
Datenschutzerklärung (Abschnitt „Auf dem Gerät“).

## Allgemeine Angaben
- **Verantwortlicher:** [Name, Anschrift, E-Mail] (Privatperson, Betreiber der App
  avlreminder). Kein Datenschutzbeauftragter: Art. 37 trifft nicht zu, § 38 Abs. 1
  BDSG verlangt ihn erst ab 20 Personen, **oder** wenn eine Verarbeitung einer
  Pflicht-DSFA unterliegt (Satz 2). Deshalb hält [dsfa.md](dsfa.md) fest, ob die DSFA
  Pflicht oder freiwillig ist.
- **Auftragsverarbeiter:** Google Cloud (Vertragspartner bei Rechnungsadresse in
  Europa: Google Cloud EMEA Limited, Irland; auf einer Rechnung bestätigen).
  Grundlage: Cloud Data Processing Addendum (CDPA), Fassung vom 2026-06-08,
  **akzeptiert am 2026-11-14** von Kevin in der Cloud Console (Rechtliche Hinweise und
  Compliance). Unterauftragsverarbeiter von Google nach dessen Liste; Übermittlungen in
  Drittländer (v. a. Google LLC, USA) über die Standardvertragsklauseln im CDPA und das
  EU-US Data Privacy Framework. Die übrigen Angaben auf der Seite (Bestätigung der
  DSGVO, EU-Vertreter, Aufsichtsbehörde) gelten nur bei Rechnungsadresse bzw. Sitz
  außerhalb Europas und bleiben leer; einen Datenschutzbeauftragten gibt es nicht.
- **Löschen bei Google:** Was wir löschen, entfernt Google aus seinen Systemen (auch
  Sicherungen) so bald wie möglich, spätestens nach **180 Tagen** (CDPA 6.1).
- **Keine weiteren Empfänger.** GitHub und Anthropic bekommen keine Daten von Nutzern
  (Ausnahme Diagnosen, V4).
- **Technische und organisatorische Maßnahmen:** [toms.md](toms.md).

## Datenbestände
Damit die Tätigkeiten unten kurz bleiben, hier einmal, was wo liegt.

| Ort | Inhalt | Personenbezug | Frist |
|---|---|---|---|
| Firestore `google_kennungen` | Kennung (HMAC-SHA256 aus Pfeffer und Google-Konto-ID), Konto-ID | Pseudonym | bis Konto löschen |
| Firestore `konten` | Konto-ID (128 Bit Zufall), Tag der Erstellung, Tag der letzten Anmeldung oder Erneuerung, Termin einer beantragten Löschung | Pseudonym | bis Konto löschen; P5: nach 24 Monaten ohne Anmeldung Termin in 7 Tagen, dann gelöscht |
| Firestore `geraete` | Geräte-ID, Konto-ID, öffentlicher Geräteschlüssel, gesperrt/freigeschaltet, Zeitpunkte | Pseudonym | bis Konto löschen; P5: 90 Tage nach dem Sperren durch einen Grabstein ersetzt |
| Firestore `geraete_grabsteine` | Geräte-ID und Konto-ID eines Geräts, das 90 Tage gesperrt war | Pseudonym | bis Konto löschen (hält das gestohlene Gerät gesperrt) |
| Firestore `sitzungen` | Hash des Tokens, Konto-ID, Geräte-ID, Ablauf | Pseudonym | 1 Stunde, dann TTL |
| Firestore `backups` | Schlüssel-Backup (Chiffrat), Version, öffentlicher Freischaltschlüssel | Pseudonym, Inhalt verschlüsselt | bis Konto oder Backup löschen |
| Firestore `xwing_schluessel` (B3b-2) | privater X-Wing-Schlüssel der Person, mit ihrem Tresorschlüssel verschlüsselt | Pseudonym, Inhalt verschlüsselt; nur für freigeschaltete Geräte des Kontos | bis Konto oder Backup löschen |
| Firestore `buendel` (B3a) | öffentliche Schlüssel einer Person (signiert), Version, Konto-ID | Pseudonym; abrufbar für jedes freigeschaltete Gerät, das die Konto-ID kennt | bis Konto löschen |
| Firestore `geraete_log/{konto}/eintraege` (B3a) | signierte Einträge: Geräte-ID, freigeschaltet/gesperrt, ob X-Wing, Nummer | Pseudonym | bis Konto löschen |
| Firestore `freigaben/{freigabe}` (B3b) | Konto-IDs der Mitglieder, Zahl der Operationen | Pseudonym; nur für Mitglieder lesbar | bis das letzte Mitglied sein Konto löscht |
| Firestore `freigaben/{freigabe}/umschlaege` (B3b) | Freigabe-Schlüssel, für ein Mitglied verschlüsselt (HPKE); Absender, Empfänger, Stufe | Inhalt verschlüsselt, IDs pseudonym | bis der Empfänger sein Konto löscht |
| Firestore `freigaben/{freigabe}/log` (B3b) | Operationen Ende-zu-Ende verschlüsselt; Absender-Konto-ID, Zeitpunkt | Inhalt verschlüsselt, IDs pseudonym | bis die Freigabe gelöscht wird (E-B3-9: auch nach Konto löschen, Operationen gehören allen Mitgliedern) |
| Firestore `kontingente` | Zähler je Art und Tag, je Konto oder Gerät; neue Geräte je Kennung (HMAC der Google-ID) | Pseudonym | TTL nach etwa 2 Tagen, dann wenige Tage Verzögerung |
| Bucket `…-datensicherung` | Datensicherung der App (Chiffrat bis 8 MiB), Größe, Zeitpunkt; ältere Fassungen | Pseudonym, Inhalt verschlüsselt | bis Löschen; ältere Fassungen 7 Tage, höchstens 200 |
| Bucket `…-diagnose` | Diagnose-Log (unverschlüsselt, ohne Inhalte) | Pseudonym | 14 Tage |
| Log-Bucket `logs-eu` | Anfrage-Logs von Cloud Run (IP-Adresse, User-Agent, Prozedur, Zeit, Status), Server-Logs (Konto-ID, Geräte-ID, Größe, Ergebnis) | IP-Adresse; Pseudonyme | 30 Tage |
| Log-Bucket `_Required` (global) | Admin-Audit-Logs (Änderungen an Ressourcen, vor allem durch Kevin und Dienstkonten) | nur Betreiber | 400 Tage (Google, nicht änderbar) |
| Umgebung des Dienstes | Freigabeliste (Kennungen), Konten mit Diagnose-Erlaubnis (Konto-IDs) | Pseudonym | bis Austragen (README K3) |
| Arbeitsspeicher (flüchtig) | Google-ID-Token beim Anmelden (enthält Google-Konto-ID und je nach Google auch E-Mail-Adresse, Name, Bild) | direkt | nur für die Prüfung, nicht gespeichert, nicht geloggt |

## V1 Anmeldung, Konto und Geräte
- **Zweck:** Zugang zum Cloud-Backup nur für zugelassene Personen und ihre Geräte;
  Geräte einzeln sperren; Konto löschen.
- **Betroffene:** Nutzer der App mit Cloud-Backup (heute nur Kevin; später Tester).
- **Daten:** Kennung, Konto-ID, Geräte-IDs und öffentliche Geräteschlüssel,
  Sitzungen, Termine; flüchtig das Google-ID-Token. Die Freigabeliste mit Kennungen.
- **Rechtsgrundlage:** Art. 6 Abs. 1 lit. b (Nutzungsvertrag: Bereitstellung des
  Backups). Freigabeliste: lit. b (wer teilnimmt) und lit. f (Kosten und Missbrauch
  begrenzen).
- **Herkunft:** App; Google bestätigt die Anmeldung (Google ist für das Google-Konto
  selbst Verantwortlicher).
- **Löschung:** Konto löschen (B1) löscht alles sofort bzw. nach 7 Tagen Wartezeit
  ([betroffenenrechte.md](betroffenenrechte.md)); Sitzungen nach 1 Stunde; Fristen P5.

## V2 Schlüssel-Backup
- **Zweck:** Wiederherstellen der Schlüssel auf einem neuen Gerät mit dem
  Wiederherstellungsschlüssel.
- **Daten:** Chiffrat von Personen- und Tresorschlüssel. Der Betreiber kann es nicht
  entschlüsseln (Wiederherstellungsschlüssel nur bei der Person).
- **Rechtsgrundlage:** Art. 6 Abs. 1 lit. b.
- **Löschung:** mit dem Konto oder einzeln in der App.

## V3 Datensicherung (Cloud-Backup)
- **Zweck:** Sicherung der App-Daten (Erinnerungen, Erledigungen, Orte; ohne Fotos und
  Audio) für den Fall, dass das Gerät verloren geht.
- **Daten:** Chiffrat, verschlüsselt auf dem Gerät mit dem Tresorschlüssel. Der
  Betreiber sieht nur Größe, Zeitpunkt und Häufigkeit. Die Inhalte **können
  Gesundheitsdaten sein** (Art. 9, z. B. Medikamente); siehe [dsfa.md](dsfa.md).
- **Rechtsgrundlage:** Art. 6 Abs. 1 lit. b. Für Art. 9: Der Betreiber kann die
  Inhalte nie lesen; ob es trotzdem einer ausdrücklichen Einwilligung (Art. 9 Abs. 2
  lit. a) bedarf, ist eine Frage für die Prüfung vor B6. Empfehlung bis dahin: Die App
  holt beim Einschalten des Backups die ausdrückliche Einwilligung ein, mit Hinweis
  auf mögliche Gesundheitsdaten.
- **Löschung:** *Sicherung löschen* in der App (sofort, alle Fassungen), *Konto
  löschen*; ältere Fassungen nach 7 Tagen.

## V4 Diagnose-Log
- **Zweck:** Fehler der App finden ([diagnose-entwurf.md](../diagnose-entwurf.md)).
- **Betroffene:** nur Konten mit Diagnose-Erlaubnis (heute nur Kevin, P9).
- **Daten:** feste Ereignisse mit Zahlen und Aufzählungen, App- und Android-Version,
  Gerätemodell, Stacktraces ohne Meldungstext. Keine Inhalte (per Konstruktion).
- **Rechtsgrundlage:** Art. 6 Abs. 1 lit. a, Einwilligung je Sendung (Knopf).
- **Empfänger:** Kevin; Anthropic (Claude liest die Logs; Übermittlung in die USA).
  Für andere Personen als Kevin erst mit Auftragsverarbeitungsvertrag (P9, Kap. 10).
- **Löschung:** 14 Tage; mit Konto löschen; lokale Kopie `.diagnose/` beim nächsten
  Lauf von `diagnose-holen.sh`.

## V5 Betrieb, Logs und Missbrauchsschutz
- **Zweck:** Fehlersuche, Abwehr von Missbrauch und Angriffen, Kosten begrenzen
  (Tageszähler, Alarme, Kill-Switch).
- **Daten:** Anfrage-Logs mit IP-Adresse und User-Agent, Server-Logs mit Konto- und
  Geräte-ID, Tageszähler. Keine Inhalte.
- **Rechtsgrundlage:** Art. 6 Abs. 1 lit. f (berechtigtes Interesse: sicherer und
  bezahlbarer Betrieb). Abwägung: kurze Frist, nur pseudonyme IDs, kein Profil, keine
  Weitergabe.
- **Löschung:** Logs 30 Tage (einzeln nicht löschbar, Kap. 11, 2026-11-01),
  Tageszähler nach wenigen Tagen.

## Später
- **B3 Teilen:** Mitglieder einer Freigabe, Umschläge, Operationen; Empfänger sind
  andere Nutzer.
- **B4 Push (FCM):** Geräte-Token bei Google, inhaltslose Nachrichten; Drittland.
- **B5 KI:** Klartext an Vertex AI (EU-Endpunkt), Einwilligung je Anfrage, keine
  Speicherung.
