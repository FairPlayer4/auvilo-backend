package speicher

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"time"

	"cloud.google.com/go/firestore"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
)

// Namen der Sammlungen in Firestore (siehe docs/b1-entwurf.md).
const (
	sammlungKennungen = "google_kennungen" // Dokument-ID: Kennung (HMAC)
	sammlungKonten    = "konten"           // Dokument-ID: Konto-ID
	sammlungGeraete   = "geraete"          // Dokument-ID: Geräte-ID
	sammlungSitzungen = "sitzungen"        // Dokument-ID: Hash des Tokens; TTL auf laeuft_ab
	sammlungBackups   = "backups"          // Dokument-ID: Konto-ID (siehe docs/b2-entwurf.md)
	// Begrabene Geräte (GeraetBegraben); Dokument-ID: Geräte-ID.
	sammlungGrabsteine = "geraete_grabsteine"
)

// Dokumente, wie sie in Firestore liegen. Die Tags "firestore:..." geben die
// Feldnamen in der Datenbank an (wie [JsonPropertyName] in C#).
type kennungDok struct {
	KontoID string `firestore:"konto_id"`
}

type kontoDok struct {
	Erstellt time.Time `firestore:"erstellt"` // nur der Tag (Datensparsamkeit)
	// Gesetzt, solange eine Löschung beantragt ist (KontoLoeschen).
	LoeschenAb *time.Time `firestore:"loeschen_ab,omitempty"`
	// Tag der letzten Anmeldung oder Erneuerung (aktivTag), für die Frist aus
	// P5. Fehlt bei Konten aus der Zeit davor bis zur nächsten Aktivität.
	ZuletztAktiv *time.Time `firestore:"zuletzt_aktiv,omitempty"`
}

// zuletztAktiv liefert den Tag der letzten Aktivität (Nullwert = keiner).
func (k kontoDok) zuletztAktiv() time.Time {
	if k.ZuletztAktiv == nil {
		return time.Time{}
	}
	return k.ZuletztAktiv.UTC()
}

// grabsteinDok: Von einem begrabenen Gerät bleibt nur das Konto, damit
// Anmelden es weiter ablehnt und KontoEntfernen den Grabstein findet.
type grabsteinDok struct {
	KontoID string `firestore:"konto_id"`
}

type geraetDok struct {
	KontoID    string `firestore:"konto_id"`
	Schluessel []byte `firestore:"schluessel"`
	Gesperrt   bool   `firestore:"gesperrt"`
	// Fehlt bei Geräten aus der Zeit vor E-B2b-13: dann false.
	Freigeschaltet bool       `firestore:"freigeschaltet"`
	Erstellt       time.Time  `firestore:"erstellt"`
	GesperrtAm     *time.Time `firestore:"gesperrt_am,omitempty"`
}

type sitzungDok struct {
	KontoID  string    `firestore:"konto_id"`
	GeraetID string    `firestore:"geraet_id"`
	LaeuftAb time.Time `firestore:"laeuft_ab"`
}

type backupDok struct {
	Chiffrat             []byte    `firestore:"chiffrat"`
	Freischaltschluessel []byte    `firestore:"freischaltschluessel,omitempty"`
	Version              int64     `firestore:"version"`
	Geaendert            time.Time `firestore:"geaendert_am"`
}

// Firestore speichert in der Firestore-Datenbank des Projekts.
type Firestore struct {
	c *firestore.Client
}

// NeuerFirestore nutzt einen fertigen Client (Erzeugen und Schließen macht der
// Aufrufer). Ist FIRESTORE_EMULATOR_HOST gesetzt, spricht der Client mit dem
// lokalen Emulator statt mit GCP.
func NeuerFirestore(c *firestore.Client) *Firestore {
	return &Firestore{c: c}
}

var _ Speicher = (*Firestore)(nil)

// nichtGefunden erkennt den Fehler "Dokument gibt es nicht".
func nichtGefunden(err error) bool {
	return status.Code(err) == codes.NotFound
}

// Anmelden erfüllt Speicher.Anmelden.
//
// KRITISCH: Kennung, Konto, Gerät (samt Sperre und Konto-Zugehörigkeit) werden
// in derselben Transaktion gelesen, in der geschrieben wird. Sonst könnten zwei
// gleichzeitige Erst-Anmeldungen zwei Konten anlegen oder ein gerade gesperrtes
// Gerät eine Sitzung bekommen. Für ein neues Gerät werden dort auch die übrigen
// Geräte und das Backup gelesen (Freischaltung).
//
// Grenze: Melden sich zwei neue Geräte eines Kontos, das nichts zu schützen
// hat, im selben Augenblick an, sieht keins das andere, und beide werden
// freigeschaltet. Geschützt ist dabei noch nichts; ab dem ersten
// freigeschalteten Gerät oder Backup greift die Regel. Aus demselben Grund
// können gleichzeitige Anmeldungen MaxOffeneGeraete um wenige überschreiten.
func (f *Firestore) Anmelden(ctx context.Context, kennung string, g Geraet, s NeueSitzung) (AnmeldeErgebnis, error) {
	var ergebnis AnmeldeErgebnis
	// RunTransaction wiederholt die Funktion bei Konflikten mit gleichzeitigen
	// Änderungen. In Firestore-Transaktionen müssen alle Lesezugriffe vor den
	// Schreibzugriffen kommen.
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		ergebnis = AnmeldeErgebnis{}
		kennungRef := f.c.Collection(sammlungKennungen).Doc(kennung)
		geraetRef := f.c.Collection(sammlungGeraete).Doc(g.ID)

		// Lesen
		var kd kennungDok
		kennungSnap, err := tx.Get(kennungRef)
		switch {
		case err == nil:
			if err := kennungSnap.DataTo(&kd); err != nil {
				return err
			}
		case nichtGefunden(err):
			kd.KontoID = neueKontoID()
			ergebnis.NeuesKonto = true
		default:
			return err
		}
		ergebnis.KontoID = kd.KontoID
		kontoRef := f.c.Collection(sammlungKonten).Doc(kd.KontoID)

		// Gerät und Konto in einem Aufruf: Jede weitere Runde zum Server
		// verlängert die Transaktion, und ein gleichzeitiges Sperren gewinnt
		// dann fast immer (Rennen im Vertragstest).
		// GetAll liefert fehlende Dokumente ohne Fehler, mit Exists() == false.
		snaps, err := tx.GetAll([]*firestore.DocumentRef{geraetRef, kontoRef})
		if err != nil {
			return err
		}
		geraetSnap, kontoSnap := snaps[0], snaps[1]
		aktivSchreiben := false
		if !ergebnis.NeuesKonto && kontoSnap.Exists() {
			var konto kontoDok
			if err := kontoSnap.DataTo(&konto); err != nil {
				return err
			}
			aktivSchreiben = mussAktivSchreiben(konto.zuletztAktiv(), aktivTag(g.Erstellt))
		}

		geraetNeu := !geraetSnap.Exists()
		if !geraetNeu {
			var gd geraetDok
			if err := geraetSnap.DataTo(&gd); err != nil {
				return err
			}
			if gd.KontoID != kd.KontoID {
				return ErrGeraetFremd
			}
			if gd.Gesperrt {
				return ErrGeraetGesperrt
			}
			ergebnis.Freigeschaltet = gd.Freigeschaltet
		}
		if geraetNeu {
			// KRITISCH: Ein begrabenes Gerät bleibt gesperrt.
			if err := f.grabsteinPruefen(tx, g.ID, kd.KontoID); err != nil {
				return err
			}
			geraete, err := f.geraeteIn(tx, kd.KontoID)
			if err != nil {
				return err
			}
			mitSchluessel, err := f.backupMitSchluessel(tx, kd.KontoID)
			if err != nil {
				return err
			}
			frei, err := neuesGeraetFreigeschaltet(geraete, mitSchluessel)
			if err != nil {
				return err
			}
			ergebnis.Freigeschaltet = frei
		}

		// Schreiben
		if ergebnis.NeuesKonto {
			if err := tx.Create(kennungRef, kd); err != nil {
				return err
			}
			tag := aktivTag(g.Erstellt)
			konto := kontoDok{Erstellt: tag, ZuletztAktiv: &tag}
			if err := tx.Create(kontoRef, konto); err != nil {
				return err
			}
		}
		if aktivSchreiben {
			if err := tx.Update(kontoRef, []firestore.Update{{Path: "zuletzt_aktiv", Value: aktivTag(g.Erstellt)}}); err != nil {
				return err
			}
		}
		if geraetNeu {
			gd := geraetDok{
				KontoID:        kd.KontoID,
				Schluessel:     g.Schluessel,
				Freigeschaltet: ergebnis.Freigeschaltet,
				Erstellt:       g.Erstellt.UTC().Truncate(time.Millisecond),
			}
			if err := tx.Create(geraetRef, gd); err != nil {
				return err
			}
		}
		return tx.Create(f.c.Collection(sammlungSitzungen).Doc(s.Hash), sitzungDok{
			KontoID:  kd.KontoID,
			GeraetID: g.ID,
			LaeuftAb: s.LaeuftAb.UTC().Truncate(time.Millisecond),
		})
	})
	if err != nil {
		return AnmeldeErgebnis{}, fmt.Errorf("anmelden: %w", err)
	}
	return ergebnis, nil
}

// grabsteinPruefen liest in der Transaktion, ob die Geräte-ID begraben ist:
// im eigenen Konto ErrGeraetGesperrt, in einem anderen ErrGeraetFremd.
func (f *Firestore) grabsteinPruefen(tx *firestore.Transaction, geraetID, kontoID string) error {
	snap, err := tx.Get(f.c.Collection(sammlungGrabsteine).Doc(geraetID))
	if nichtGefunden(err) {
		return nil
	}
	if err != nil {
		return err
	}
	var gs grabsteinDok
	if err := snap.DataTo(&gs); err != nil {
		return err
	}
	if gs.KontoID != kontoID {
		return ErrGeraetFremd
	}
	return ErrGeraetGesperrt
}

// geraeteIn liest die Geräte eines Kontos in der Transaktion (für die Regeln
// in speicher.go). Nur lesen: muss vor allen Schreibzugriffen der Transaktion
// stehen.
func (f *Firestore) geraeteIn(tx *firestore.Transaction, kontoID string) ([]Geraet, error) {
	snaps, err := tx.Documents(f.c.Collection(sammlungGeraete).Where("konto_id", "==", kontoID)).GetAll()
	if err != nil {
		return nil, err
	}
	liste := make([]Geraet, 0, len(snaps))
	for _, snap := range snaps {
		g, err := geraetAus(snap)
		if err != nil {
			return nil, err
		}
		liste = append(liste, g)
	}
	return liste, nil
}

// backupMitSchluessel liest in der Transaktion, ob das Konto ein Backup mit
// Freischaltschlüssel hat.
func (f *Firestore) backupMitSchluessel(tx *firestore.Transaction, kontoID string) (bool, error) {
	snap, err := tx.Get(f.c.Collection(sammlungBackups).Doc(kontoID))
	if nichtGefunden(err) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	var bd backupDok
	if err := snap.DataTo(&bd); err != nil {
		return false, err
	}
	return len(bd.Freischaltschluessel) > 0, nil
}

// Geraet erfüllt Speicher.Geraet. Fehlt das Gerät, wird der Grabstein gelesen
// (ein zweiter Lesezugriff nur für unbekannte und begrabene Geräte).
func (f *Firestore) Geraet(ctx context.Context, geraetID string) (Geraet, error) {
	snap, err := f.c.Collection(sammlungGeraete).Doc(geraetID).Get(ctx)
	if err == nil {
		return geraetAus(snap)
	}
	if !nichtGefunden(err) {
		return Geraet{}, err
	}
	snap, err = f.c.Collection(sammlungGrabsteine).Doc(geraetID).Get(ctx)
	if nichtGefunden(err) {
		return Geraet{}, ErrNichtGefunden
	}
	if err != nil {
		return Geraet{}, err
	}
	var gs grabsteinDok
	if err := snap.DataTo(&gs); err != nil {
		return Geraet{}, err
	}
	return begraben(geraetID, gs.KontoID), nil
}

// KennungVon erfüllt Speicher.KennungVon. Die Kennung ist die Dokument-ID;
// gesucht wird über das Feld konto_id (wie beim Sperren des Kontos).
func (f *Firestore) KennungVon(ctx context.Context, kontoID string) (string, error) {
	snaps, err := f.c.Collection(sammlungKennungen).Where("konto_id", "==", kontoID).Limit(1).Documents(ctx).GetAll()
	if err != nil {
		return "", err
	}
	if len(snaps) == 0 {
		return "", ErrNichtGefunden
	}
	return snaps[0].Ref.ID, nil
}

// SitzungAnlegen erfüllt Speicher.SitzungAnlegen.
//
// KRITISCH: Die Sperre wird in derselben Transaktion gelesen, in der die
// Sitzung entsteht. Läse man das Gerät vorher (außerhalb), könnte ein
// gleichzeitiges Sperren die neue Sitzung übersehen. Das Konto wird mitgelesen,
// damit zuletzt_aktiv höchstens einmal am Tag geschrieben wird; fehlt es, wird
// nur die Sitzung angelegt.
func (f *Firestore) SitzungAnlegen(ctx context.Context, geraetID string, s NeueSitzung, jetzt time.Time) (string, error) {
	var kontoID string
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		snap, err := tx.Get(f.c.Collection(sammlungGeraete).Doc(geraetID))
		if nichtGefunden(err) {
			return ErrNichtGefunden
		}
		if err != nil {
			return err
		}
		g, err := geraetAus(snap)
		if err != nil {
			return err
		}
		if g.Gesperrt {
			return ErrGeraetGesperrt
		}
		kontoID = g.KontoID
		kontoRef := f.c.Collection(sammlungKonten).Doc(g.KontoID)
		konto, err := kontoIn(tx, kontoRef)
		if err != nil && !errors.Is(err, ErrNichtGefunden) {
			return err
		}
		aktivSchreiben := err == nil && mussAktivSchreiben(konto.zuletztAktiv(), aktivTag(jetzt))
		if err := tx.Create(f.c.Collection(sammlungSitzungen).Doc(s.Hash), sitzungDok{
			KontoID:  g.KontoID,
			GeraetID: geraetID,
			LaeuftAb: s.LaeuftAb.UTC().Truncate(time.Millisecond),
		}); err != nil {
			return err
		}
		if !aktivSchreiben {
			return nil
		}
		return tx.Update(kontoRef, []firestore.Update{{Path: "zuletzt_aktiv", Value: aktivTag(jetzt)}})
	})
	if err != nil {
		return "", fmt.Errorf("Sitzung anlegen: %w", err)
	}
	return kontoID, nil
}

func (f *Firestore) Sitzung(ctx context.Context, hash string) (Sitzung, error) {
	snap, err := f.c.Collection(sammlungSitzungen).Doc(hash).Get(ctx)
	if nichtGefunden(err) {
		return Sitzung{}, ErrNichtGefunden
	}
	if err != nil {
		return Sitzung{}, err
	}
	var sd sitzungDok
	if err := snap.DataTo(&sd); err != nil {
		return Sitzung{}, err
	}
	return Sitzung{Hash: hash, KontoID: sd.KontoID, GeraetID: sd.GeraetID, LaeuftAb: sd.LaeuftAb.UTC()}, nil
}

func (f *Firestore) Geraete(ctx context.Context, kontoID string) ([]Geraet, error) {
	// Nur ein Gleichheitsfilter: braucht keinen zusammengesetzten Index.
	// Sortiert wird danach in Go.
	snaps, err := f.c.Collection(sammlungGeraete).Where("konto_id", "==", kontoID).Documents(ctx).GetAll()
	if err != nil {
		return nil, err
	}
	var liste []Geraet
	for _, snap := range snaps {
		g, err := geraetAus(snap)
		if err != nil {
			return nil, err
		}
		liste = append(liste, g)
	}
	sortiereGeraete(liste)
	return liste, nil
}

// sitzungenJeStapel: so viele Sitzungen löscht GeraetSperren je Transaktion.
// Bleibt weit unter den Grenzen einer Firestore-Transaktion (10 MiB).
const sitzungenJeStapel = 400

// GeraetSperren erfüllt Speicher.GeraetSperren.
//
// KRITISCH: Erst das Gerät sperren (eine Transaktion, die nur das Gerät liest
// und schreibt), dann die Sitzungen in Stapeln löschen. Ab dem ersten Schritt
// stellen SitzungAnlegen und Anmelden keine Sitzung mehr aus, und der
// Interceptor lehnt die vorhandenen ab.
func (f *Firestore) GeraetSperren(ctx context.Context, kontoID, geraetID string, jetzt time.Time) error {
	if err := f.sperreGeraet(ctx, kontoID, geraetID, jetzt); err != nil {
		// errors.Is funktioniert weiter, weil %w den Fehler einpackt.
		return fmt.Errorf("Gerät sperren: %w", err)
	}
	if err := f.loescheSitzungen(ctx, geraetID); err != nil {
		return fmt.Errorf("Sitzungen des gesperrten Geräts löschen: %w", err)
	}
	return nil
}

func (f *Firestore) sperreGeraet(ctx context.Context, kontoID, geraetID string, jetzt time.Time) error {
	return f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		geraetRef := f.c.Collection(sammlungGeraete).Doc(geraetID)
		snap, err := tx.Get(geraetRef)
		if nichtGefunden(err) {
			return ErrNichtGefunden
		}
		if err != nil {
			return err
		}
		g, err := geraetAus(snap)
		if err != nil {
			return err
		}
		if g.KontoID != kontoID {
			return ErrNichtGefunden
		}
		if g.Gesperrt {
			return nil // schon gesperrt: Zeitpunkt der ersten Sperre bleibt
		}
		return tx.Update(geraetRef, []firestore.Update{
			{Path: "gesperrt", Value: true},
			{Path: "gesperrt_am", Value: jetzt.UTC().Truncate(time.Millisecond)},
		})
	})
}

// loescheSitzungen löscht alle Sitzungen eines Geräts. Endet, wenn keine mehr
// da ist; das gesperrte Gerät bekommt keine neuen.
func (f *Firestore) loescheSitzungen(ctx context.Context, geraetID string) error {
	return f.loescheAlle(ctx, f.c.Collection(sammlungSitzungen).Where("geraet_id", "==", geraetID))
}

// loescheAlle löscht alle Dokumente, die die Abfrage findet, je Transaktion
// höchstens sitzungenJeStapel. Sie läuft, bis die Abfrage nichts mehr findet;
// kämen ständig neue Dokumente dazu, endete sie nicht. Daher nur für
// Sitzungen gesperrter Geräte und Daten fälliger Konten, die keine neuen
// bekommen.
func (f *Firestore) loescheAlle(ctx context.Context, q firestore.Query) error {
	for {
		// Select() ohne Felder: nur die Verweise, nicht die Inhalte.
		snaps, err := q.Select().Limit(sitzungenJeStapel).Documents(ctx).GetAll()
		if err != nil {
			return err
		}
		if len(snaps) == 0 {
			return nil
		}
		err = f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
			for _, s := range snaps {
				if err := tx.Delete(s.Ref); err != nil {
					return err
				}
			}
			return nil
		})
		if err != nil {
			return err
		}
	}
}

// GeraetFreischalten erfüllt Speicher.GeraetFreischalten. Lesen und Schreiben
// in einer Transaktion: Ein gleichzeitig gesperrtes Gerät wird nicht
// freigeschaltet.
func (f *Firestore) GeraetFreischalten(ctx context.Context, kontoID, geraetID string) error {
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		ref := f.c.Collection(sammlungGeraete).Doc(geraetID)
		snap, err := tx.Get(ref)
		if nichtGefunden(err) {
			return ErrNichtGefunden
		}
		if err != nil {
			return err
		}
		g, err := geraetAus(snap)
		if err != nil {
			return err
		}
		if err := darfFreischalten(g, true, kontoID); err != nil {
			return err
		}
		return tx.Update(ref, []firestore.Update{{Path: "freigeschaltet", Value: true}})
	})
	if err != nil {
		return fmt.Errorf("Gerät freischalten: %w", err)
	}
	return nil
}

// BackupSpeichern erfüllt Speicher.BackupSpeichern.
//
// KRITISCH: Version lesen und Backup schreiben in einer Transaktion. Ändert
// ein anderes Gerät das Backup dazwischen, wiederholt Firestore die Funktion,
// und die Versionsprüfung schlägt dann fehl – nie gewinnen beide. Ebenso wird
// mit ungeschuetztFuer in der Transaktion geprüft, dass das Konto kein
// freigeschaltetes Gerät hat, und das Gerät freigeschaltet; ein gleichzeitiges
// Freischalten wiederholt sie. (Firestore verlangt erst alle Lesezugriffe, dann
// die Schreibzugriffe.)
func (f *Firestore) BackupSpeichern(ctx context.Context, kontoID string, chiffrat, freischaltschluessel []byte, erwartet int64, ungeschuetztFuer string, jetzt time.Time) (int64, error) {
	ref := f.c.Collection(sammlungBackups).Doc(kontoID)
	var neu int64
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		var aktuell int64 // 0, falls es noch keins gibt
		snap, err := tx.Get(ref)
		switch {
		case err == nil:
			var bd backupDok
			if err := snap.DataTo(&bd); err != nil {
				return err
			}
			aktuell = bd.Version
		case !nichtGefunden(err):
			return err
		}
		var geraete []Geraet
		if aktuell == erwartet && ungeschuetztFuer != "" {
			// Nur lesen, wenn es gebraucht wird (Firestore: erst alle Lesezugriffe).
			if geraete, err = f.geraeteIn(tx, kontoID); err != nil {
				return err
			}
		}
		if err := darfBackupSpeichern(aktuell, erwartet, geraete, ungeschuetztFuer); err != nil {
			return err
		}
		neu = erwartet + 1
		if err := tx.Set(ref, backupDok{
			Chiffrat:             chiffrat,
			Freischaltschluessel: freischaltschluessel,
			Version:              neu,
			Geaendert:            jetzt.UTC().Truncate(time.Millisecond),
		}); err != nil {
			return err
		}
		if ungeschuetztFuer == "" {
			return nil
		}
		return tx.Update(f.c.Collection(sammlungGeraete).Doc(ungeschuetztFuer), []firestore.Update{{Path: "freigeschaltet", Value: true}})
	})
	if err != nil {
		return 0, fmt.Errorf("Backup speichern: %w", err)
	}
	return neu, nil
}

func (f *Firestore) BackupHolen(ctx context.Context, kontoID string) (Backup, error) {
	snap, err := f.c.Collection(sammlungBackups).Doc(kontoID).Get(ctx)
	if nichtGefunden(err) {
		return Backup{}, ErrNichtGefunden
	}
	if err != nil {
		return Backup{}, err
	}
	var bd backupDok
	if err := snap.DataTo(&bd); err != nil {
		return Backup{}, err
	}
	return Backup{Chiffrat: bd.Chiffrat, Freischaltschluessel: bd.Freischaltschluessel, Version: bd.Version, Geaendert: bd.Geaendert.UTC()}, nil
}

// BackupLoeschen erfüllt Speicher.BackupLoeschen. Firestore meldet beim Löschen
// eines fehlenden Dokuments keinen Fehler. Der X-Wing-Schlüssel zuerst (siehe
// dort).
func (f *Firestore) BackupLoeschen(ctx context.Context, kontoID string) error {
	if _, err := f.c.Collection(sammlungXwing).Doc(kontoID).Delete(ctx); err != nil {
		return fmt.Errorf("X-Wing-Schlüssel löschen: %w", err)
	}
	if _, err := f.c.Collection(sammlungBackups).Doc(kontoID).Delete(ctx); err != nil {
		return fmt.Errorf("Backup löschen: %w", err)
	}
	return nil
}

// LoeschungBeantragen erfüllt Speicher.LoeschungBeantragen. Lesen und
// Schreiben in einer Transaktion, damit zwei gleichzeitige Anträge den
// früheren Termin behalten.
func (f *Firestore) LoeschungBeantragen(ctx context.Context, kontoID string, ab time.Time) (time.Time, error) {
	var termin time.Time
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		ref := f.c.Collection(sammlungKonten).Doc(kontoID)
		kd, err := kontoIn(tx, ref)
		if err != nil {
			return err
		}
		var alt time.Time
		if kd.LoeschenAb != nil {
			alt = kd.LoeschenAb.UTC()
		}
		termin = frueherTermin(alt, ab.UTC().Truncate(time.Millisecond))
		return tx.Update(ref, []firestore.Update{{Path: "loeschen_ab", Value: termin}})
	})
	if err != nil {
		return time.Time{}, fmt.Errorf("Löschung beantragen: %w", err)
	}
	return termin, nil
}

// LoeschungAbbrechen erfüllt Speicher.LoeschungAbbrechen.
//
// KRITISCH: Fälligkeit prüfen und Termin entfernen in einer Transaktion. Hat
// der Lauf schon mit dem Löschen begonnen, ist der Termin fällig, und das
// Abbrechen scheitert; ein halb gelöschtes Konto bleibt so immer fällig.
func (f *Firestore) LoeschungAbbrechen(ctx context.Context, kontoID string, jetzt time.Time) error {
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		ref := f.c.Collection(sammlungKonten).Doc(kontoID)
		kd, err := kontoIn(tx, ref)
		if errors.Is(err, ErrNichtGefunden) {
			return nil
		}
		if err != nil {
			return err
		}
		if kd.LoeschenAb == nil {
			return nil
		}
		if istFaellig(kd.LoeschenAb.UTC(), jetzt) {
			return ErrLoeschungLaeuft
		}
		return tx.Update(ref, []firestore.Update{{Path: "loeschen_ab", Value: firestore.Delete}})
	})
	if err != nil {
		return fmt.Errorf("Löschung abbrechen: %w", err)
	}
	return nil
}

// kontoIn liest das Konto in der Transaktion.
func kontoIn(tx *firestore.Transaction, ref *firestore.DocumentRef) (kontoDok, error) {
	var kd kontoDok
	snap, err := tx.Get(ref)
	if nichtGefunden(err) {
		return kd, ErrNichtGefunden
	}
	if err != nil {
		return kd, err
	}
	return kd, snap.DataTo(&kd)
}

func (f *Firestore) LoeschenAb(ctx context.Context, kontoID string) (time.Time, error) {
	kd, gibtEs, err := f.konto(ctx, kontoID)
	if err != nil || !gibtEs || kd.LoeschenAb == nil {
		return time.Time{}, err
	}
	return kd.LoeschenAb.UTC(), nil
}

// konto liest das Konto außerhalb einer Transaktion.
func (f *Firestore) konto(ctx context.Context, kontoID string) (kd kontoDok, gibtEs bool, err error) {
	snap, err := f.c.Collection(sammlungKonten).Doc(kontoID).Get(ctx)
	if nichtGefunden(err) {
		return kd, false, nil
	}
	if err != nil {
		return kd, false, err
	}
	return kd, true, snap.DataTo(&kd)
}

// FaelligeLoeschungen erfüllt Speicher.FaelligeLoeschungen. Konten ohne
// loeschen_ab stehen nicht im Index des Felds und werden nicht gefunden.
func (f *Firestore) FaelligeLoeschungen(ctx context.Context, jetzt time.Time, max int) ([]string, error) {
	ids, err := f.idsVon(ctx, f.c.Collection(sammlungKonten).Where("loeschen_ab", "<=", jetzt.UTC()), max)
	if err != nil {
		return nil, fmt.Errorf("fällige Löschungen: %w", err)
	}
	return ids, nil
}

// faellig prüft außerhalb einer Transaktion, ob ein Konto entfernt werden
// darf (gibtEs = es gibt das Konto noch). Reicht ohne Transaktion, weil ein
// fälliger Termin nicht mehr verschwindet (LoeschungAbbrechen lehnt dann ab).
func (f *Firestore) faellig(ctx context.Context, kontoID string, jetzt time.Time) (gibtEs bool, err error) {
	kd, gibtEs, err := f.konto(ctx, kontoID)
	if err != nil || !gibtEs {
		return false, err
	}
	if kd.LoeschenAb == nil || !istFaellig(kd.LoeschenAb.UTC(), jetzt) {
		return true, ErrNichtFaellig
	}
	return true, nil
}

// KontoSperren erfüllt Speicher.KontoSperren.
//
// KRITISCH: Zuerst verschwinden die Kennungen (in einer Transaktion). Eine
// Anmeldung, die die Kennung gerade gelesen hat, wiederholt Firestore dann,
// und sie legt ein neues Konto an; eine, die vorher fertig war, hat ihr Gerät
// schon geschrieben, und das Sperren danach findet es. Dann werden alle Geräte
// gesperrt und ihre Sitzungen gelöscht, zuletzt übrige Sitzungen des Kontos.
func (f *Firestore) KontoSperren(ctx context.Context, kontoID string, jetzt time.Time) error {
	gibtEs, err := f.faellig(ctx, kontoID, jetzt)
	if err != nil {
		return fmt.Errorf("Konto sperren: %w", err)
	}
	if !gibtEs {
		return nil
	}
	if err := f.loescheAlle(ctx, f.c.Collection(sammlungKennungen).Where("konto_id", "==", kontoID)); err != nil {
		return fmt.Errorf("Kennung löschen: %w", err)
	}
	geraete, err := f.Geraete(ctx, kontoID)
	if err != nil {
		return fmt.Errorf("Geräte des Kontos lesen: %w", err)
	}
	for _, g := range geraete {
		// ErrNichtGefunden: Das Gerät ist inzwischen weg (paralleler Lauf).
		if err := f.GeraetSperren(ctx, kontoID, g.ID, jetzt); err != nil && !errors.Is(err, ErrNichtGefunden) {
			return err
		}
	}
	if err := f.loescheAlle(ctx, f.c.Collection(sammlungSitzungen).Where("konto_id", "==", kontoID)); err != nil {
		return fmt.Errorf("Sitzungen des Kontos löschen: %w", err)
	}
	return nil
}

// KontoEntfernen erfüllt Speicher.KontoEntfernen. Das Konto-Dokument kommt
// zuletzt: Bricht etwas vorher ab, findet FaelligeLoeschungen das Konto wieder.
func (f *Firestore) KontoEntfernen(ctx context.Context, kontoID string, jetzt time.Time) error {
	gibtEs, err := f.faellig(ctx, kontoID, jetzt)
	if err != nil {
		return fmt.Errorf("Konto entfernen: %w", err)
	}
	if !gibtEs {
		return nil
	}
	schritte := []struct {
		was string
		q   firestore.Query
	}{
		// Kennungen noch einmal, falls KontoSperren nicht gelaufen ist.
		{"Kennung", f.c.Collection(sammlungKennungen).Where("konto_id", "==", kontoID)},
		{"Sitzungen", f.c.Collection(sammlungSitzungen).Where("konto_id", "==", kontoID)},
		{"Geräte", f.c.Collection(sammlungGeraete).Where("konto_id", "==", kontoID)},
		// Nach den Geräten: Ein gleichzeitiges Begraben findet dann kein Gerät
		// mehr, oder sein Grabstein liegt schon da und wird hier gelöscht.
		{"Grabsteine", f.c.Collection(sammlungGrabsteine).Where("konto_id", "==", kontoID)},
	}
	for _, s := range schritte {
		if err := f.loescheAlle(ctx, s.q); err != nil {
			return fmt.Errorf("Konto entfernen (%s): %w", s.was, err)
		}
	}
	if err := f.BackupLoeschen(ctx, kontoID); err != nil {
		return fmt.Errorf("Konto entfernen: %w", err)
	}
	// Bündel und Geräte-Log (E-B3-9). Neue Einträge kommen nicht mehr dazu:
	// KontoSperren hat alle Geräte gesperrt.
	if err := f.personenLoeschen(ctx, kontoID); err != nil {
		return fmt.Errorf("Konto entfernen (%w)", err)
	}
	// Aus allen Freigaben austreten (E-B3-9); die Operationen bleiben.
	if err := f.freigabenVerlassen(ctx, kontoID); err != nil {
		return fmt.Errorf("Konto entfernen (Freigaben): %w", err)
	}
	if _, err := f.c.Collection(sammlungKonten).Doc(kontoID).Delete(ctx); err != nil {
		return fmt.Errorf("Konto entfernen: %w", err)
	}
	return nil
}

// KontoBekannt erfüllt Speicher.KontoBekannt. Zuerst das Konto-Dokument (ein
// Lesezugriff, bei fast jedem Konto der Treffer), dann je eine Abfrage nach
// Kennung, Gerät und Grabstein.
func (f *Firestore) KontoBekannt(ctx context.Context, kontoID string) (bool, error) {
	if _, gibtEs, err := f.konto(ctx, kontoID); err != nil || gibtEs {
		return gibtEs, err
	}
	for _, sammlung := range []string{sammlungKennungen, sammlungGeraete, sammlungGrabsteine} {
		ids, err := f.idsVon(ctx, f.c.Collection(sammlung).Where("konto_id", "==", kontoID), 1)
		if err != nil {
			return false, fmt.Errorf("Konto bekannt (%s): %w", sammlung, err)
		}
		if len(ids) > 0 {
			return true, nil
		}
	}
	return false, nil
}

// BackupKonten erfüllt Speicher.BackupKonten (ohne Inhalte; Firestore zählt
// trotzdem einen Lesezugriff je Backup).
func (f *Firestore) BackupKonten(ctx context.Context, vor time.Time) ([]string, error) {
	snaps, err := f.c.Collection(sammlungBackups).Where("geaendert_am", "<", vor.UTC()).Select().Documents(ctx).GetAll()
	if err != nil {
		return nil, fmt.Errorf("Backup-Konten: %w", err)
	}
	ids := make([]string, 0, len(snaps))
	for _, snap := range snaps {
		ids = append(ids, snap.Ref.ID)
	}
	slices.Sort(ids)
	return ids, nil
}

// InaktiveKonten erfüllt Speicher.InaktiveKonten. Konten ohne zuletzt_aktiv
// stehen nicht im Index des Felds und werden nicht gefunden.
func (f *Firestore) InaktiveKonten(ctx context.Context, grenze time.Time, max int) ([]string, error) {
	ids, err := f.idsVon(ctx, f.c.Collection(sammlungKonten).Where("zuletzt_aktiv", "<", grenze.UTC()), max)
	if err != nil {
		return nil, fmt.Errorf("inaktive Konten: %w", err)
	}
	return ids, nil
}

// InaktivesKontoVormerken erfüllt Speicher.InaktivesKontoVormerken.
//
// KRITISCH: Aktivität lesen und Termin setzen in einer Transaktion. Schreibt
// eine Anmeldung zuletzt_aktiv dazwischen, wiederholt Firestore die Funktion,
// und das Konto ist nicht mehr inaktiv.
func (f *Firestore) InaktivesKontoVormerken(ctx context.Context, kontoID string, grenze, ab time.Time) (bool, error) {
	var geaendert bool
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		geaendert = false
		ref := f.c.Collection(sammlungKonten).Doc(kontoID)
		kd, err := kontoIn(tx, ref)
		if errors.Is(err, ErrNichtGefunden) {
			return nil
		}
		if err != nil {
			return err
		}
		if !istInaktiv(kd.zuletztAktiv(), grenze) {
			return nil
		}
		var alt time.Time
		if kd.LoeschenAb != nil {
			alt = kd.LoeschenAb.UTC()
		}
		termin := frueherTermin(alt, ab.UTC().Truncate(time.Millisecond))
		if termin.Equal(alt) {
			return nil
		}
		geaendert = true
		return tx.Update(ref, []firestore.Update{{Path: "loeschen_ab", Value: termin}})
	})
	if err != nil {
		return false, fmt.Errorf("inaktives Konto vormerken: %w", err)
	}
	return geaendert, nil
}

// LangeGesperrteGeraete erfüllt Speicher.LangeGesperrteGeraete. Nur gesperrte
// Geräte haben gesperrt_am.
func (f *Firestore) LangeGesperrteGeraete(ctx context.Context, grenze time.Time, max int) ([]string, error) {
	ids, err := f.idsVon(ctx, f.c.Collection(sammlungGeraete).Where("gesperrt_am", "<", grenze.UTC()), max)
	if err != nil {
		return nil, fmt.Errorf("lange gesperrte Geräte: %w", err)
	}
	return ids, nil
}

// GeraetBegraben erfüllt Speicher.GeraetBegraben: Gerät lesen und prüfen,
// Grabstein anlegen und Gerät löschen in einer Transaktion. So gibt es nie
// einen Augenblick ohne beides, in dem sich das Gerät neu anmelden könnte.
func (f *Firestore) GeraetBegraben(ctx context.Context, geraetID string, grenze time.Time) error {
	err := f.c.RunTransaction(ctx, func(ctx context.Context, tx *firestore.Transaction) error {
		ref := f.c.Collection(sammlungGeraete).Doc(geraetID)
		snap, err := tx.Get(ref)
		if nichtGefunden(err) {
			return nil
		}
		if err != nil {
			return err
		}
		g, err := geraetAus(snap)
		if err != nil {
			return err
		}
		if err := darfBegraben(g, grenze); err != nil {
			return err
		}
		if err := tx.Set(f.c.Collection(sammlungGrabsteine).Doc(geraetID), grabsteinDok{KontoID: g.KontoID}); err != nil {
			return err
		}
		return tx.Delete(ref)
	})
	if err != nil {
		return fmt.Errorf("Gerät begraben: %w", err)
	}
	return nil
}

// idsVon liefert die Dokument-IDs der ersten max Treffer (ohne Inhalte).
func (f *Firestore) idsVon(ctx context.Context, q firestore.Query, max int) ([]string, error) {
	snaps, err := q.Select().Limit(max).Documents(ctx).GetAll()
	if err != nil {
		return nil, err
	}
	ids := make([]string, 0, len(snaps))
	for _, snap := range snaps {
		ids = append(ids, snap.Ref.ID)
	}
	return ids, nil
}

func geraetAus(snap *firestore.DocumentSnapshot) (Geraet, error) {
	var gd geraetDok
	if err := snap.DataTo(&gd); err != nil {
		return Geraet{}, err
	}
	g := Geraet{
		ID:             snap.Ref.ID,
		KontoID:        gd.KontoID,
		Schluessel:     gd.Schluessel,
		Gesperrt:       gd.Gesperrt,
		Freigeschaltet: gd.Freigeschaltet,
		Erstellt:       gd.Erstellt.UTC(),
	}
	if gd.GesperrtAm != nil {
		g.GesperrtAm = gd.GesperrtAm.UTC()
	}
	return g, nil
}
