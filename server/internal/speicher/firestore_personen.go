package speicher

import (
	"context"
	"errors"
	"fmt"

	"cloud.google.com/go/firestore"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
)

// Bündel und Geräte-Log in Firestore (siehe personen.go, docs/b3-entwurf.md).
const (
	sammlungBuendel = "buendel" // Dokument-ID: Konto-ID
	// geraete_log/{Konto-ID}/eintraege/{Nummer}: Das Dokument geraete_log/{Konto-ID}
	// selbst gibt es nicht, nur die Untersammlung (Firestore erlaubt das). Die
	// Abfrage nach Nummer innerhalb der Untersammlung braucht keinen eigenen Index.
	sammlungGeraeteLog = "geraete_log"
	untersammlungLog   = "eintraege"
	// Verschlüsselter X-Wing-Schlüssel (B3b-2); Dokument-ID: Konto-ID.
	sammlungXwing = "xwing_schluessel"
)

type xwingDok struct {
	Chiffrat []byte `firestore:"chiffrat"`
}

type buendelDok struct {
	Inhalt   []byte `firestore:"inhalt"`
	Signatur []byte `firestore:"signatur"`
	Version  int64  `firestore:"version"`
}

type logDok struct {
	Nummer   int64  `firestore:"nummer"`
	Inhalt   []byte `firestore:"inhalt"`
	Signatur []byte `firestore:"signatur"`
}

// BuendelSpeichern erfüllt Speicher.BuendelSpeichern: Lesen und Schreiben in
// einer Transaktion.
func (f *Firestore) BuendelSpeichern(ctx context.Context, kontoID string, b Buendel) error {
	ref := f.c.Collection(sammlungBuendel).Doc(kontoID)
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		var aktuell int64 // 0, falls es noch keins gibt
		snap, err := tx.Get(ref)
		switch {
		case err == nil:
			var bd buendelDok
			if err := snap.DataTo(&bd); err != nil {
				return err
			}
			aktuell = bd.Version
		case !nichtGefunden(err):
			return err
		}
		if err := darfBuendelSpeichern(aktuell, b.Version); err != nil {
			return err
		}
		return tx.Set(ref, buendelDok(b))
	})
	if err != nil {
		return fmt.Errorf("Bündel speichern: %w", err)
	}
	return nil
}

func (f *Firestore) BuendelHolen(ctx context.Context, kontoID string) (Buendel, error) {
	snap, err := f.c.Collection(sammlungBuendel).Doc(kontoID).Get(ctx)
	if nichtGefunden(err) {
		return Buendel{}, ErrNichtGefunden
	}
	if err != nil {
		return Buendel{}, fmt.Errorf("Bündel holen: %w", err)
	}
	var bd buendelDok
	if err := snap.DataTo(&bd); err != nil {
		return Buendel{}, fmt.Errorf("Bündel holen: %w", err)
	}
	return Buendel(bd), nil
}

// logEintraege ist die Untersammlung mit dem Geräte-Log eines Kontos.
func (f *Firestore) logEintraege(kontoID string) *firestore.CollectionRef {
	return f.c.Collection(sammlungGeraeteLog).Doc(kontoID).Collection(untersammlungLog)
}

// logDokID: Nummer mit führenden Nullen, damit die Dokumente in der Konsole
// in der richtigen Reihenfolge stehen.
func logDokID(nummer int64) string { return fmt.Sprintf("%010d", nummer) }

// GeraeteLogAnhaengen erfüllt Speicher.GeraeteLogAnhaengen. Ob die Nummer
// frei ist und der Eintrag davor existiert, liest die Transaktion; tx.Create
// schlägt außerdem fehl, wenn das Dokument inzwischen existiert. Wer zwei
// gleichzeitige Anhänge mit derselben Nummer verliert, bekommt ErrLogNummer.
func (f *Firestore) GeraeteLogAnhaengen(ctx context.Context, kontoID string, e LogEintrag) error {
	eintraege := f.logEintraege(kontoID)
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		// Ungültige Nummern ohne Lesen ablehnen (auch kein Dokument "-000000001").
		if err := darfLogAnhaengen(e.Nummer, false, true); err != nil {
			return err
		}
		belegt, err := gibtEs(tx, eintraege.Doc(logDokID(e.Nummer)))
		if err != nil {
			return err
		}
		vorgaengerDa := true
		if e.Nummer > 1 {
			if vorgaengerDa, err = gibtEs(tx, eintraege.Doc(logDokID(e.Nummer-1))); err != nil {
				return err
			}
		}
		if err := darfLogAnhaengen(e.Nummer, belegt, vorgaengerDa); err != nil {
			return err
		}
		return tx.Create(eintraege.Doc(logDokID(e.Nummer)), logDok(e))
	})
	if status.Code(err) == codes.AlreadyExists {
		err = ErrLogNummer
	}
	if err != nil && !errors.Is(err, ErrLogNummer) && !errors.Is(err, ErrLogVoll) {
		return fmt.Errorf("Geräte-Log anhängen: %w", err)
	}
	return err
}

// gibtEs liest in der Transaktion, ob es das Dokument gibt.
func gibtEs(tx *firestore.Transaction, ref *firestore.DocumentRef) (bool, error) {
	_, err := tx.Get(ref)
	switch {
	case err == nil:
		return true, nil
	case nichtGefunden(err):
		return false, nil
	default:
		return false, err
	}
}

func (f *Firestore) GeraeteLogHolen(ctx context.Context, kontoID string, ab int64, max int) ([]LogEintrag, error) {
	snaps, err := f.logEintraege(kontoID).Where("nummer", ">=", ab).OrderBy("nummer", firestore.Asc).Limit(max).Documents(ctx).GetAll()
	if err != nil {
		return nil, fmt.Errorf("Geräte-Log holen: %w", err)
	}
	liste := make([]LogEintrag, 0, len(snaps))
	for _, s := range snaps {
		var ld logDok
		if err := s.DataTo(&ld); err != nil {
			return nil, fmt.Errorf("Geräte-Log holen: %w", err)
		}
		liste = append(liste, LogEintrag(ld))
	}
	return liste, nil
}

// personenLoeschen löscht Bündel und Geräte-Log des Kontos (für KontoEntfernen).
func (f *Firestore) personenLoeschen(ctx context.Context, kontoID string) error {
	if err := f.loescheAlle(ctx, f.logEintraege(kontoID).Query); err != nil {
		return fmt.Errorf("Geräte-Log: %w", err)
	}
	if _, err := f.c.Collection(sammlungBuendel).Doc(kontoID).Delete(ctx); err != nil {
		return fmt.Errorf("Bündel: %w", err)
	}
	return nil
}

// XwingSchluesselAblegen erfüllt Speicher.XwingSchluesselAblegen. Create
// schlägt in Firestore selbst fehl, wenn es das Dokument schon gibt; zwei
// gleichzeitige Aufrufe schaffen es also nie beide.
// XwingSchluesselAblegen legt in einer Transaktion an: Erst lesen, dann anlegen.
// Ein einfaches Create genügte in der Cloud, aber bei gleichzeitigen Geräten
// bricht der Emulator es mit „Aborted“ ab; RunTransaction wiederholt dann, und
// der zweite Durchlauf sieht den Schlüssel des schnelleren Geräts.
func (f *Firestore) XwingSchluesselAblegen(ctx context.Context, kontoID string, chiffrat []byte) error {
	ref := f.c.Collection(sammlungXwing).Doc(kontoID)
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		da, err := gibtEs(tx, ref)
		if err != nil {
			return err
		}
		// KRITISCH: Nie überschreiben; sonst hätten zwei Geräte verschiedene Schlüssel.
		if da {
			return ErrVergeben
		}
		return tx.Create(ref, xwingDok{Chiffrat: chiffrat})
	})
	if status.Code(err) == codes.AlreadyExists {
		err = ErrVergeben
	}
	if err != nil && !errors.Is(err, ErrVergeben) {
		return fmt.Errorf("X-Wing-Schlüssel ablegen: %w", err)
	}
	return err
}

func (f *Firestore) XwingSchluesselHolen(ctx context.Context, kontoID string) ([]byte, error) {
	snap, err := f.c.Collection(sammlungXwing).Doc(kontoID).Get(ctx)
	if nichtGefunden(err) {
		return nil, ErrNichtGefunden
	}
	if err != nil {
		return nil, fmt.Errorf("X-Wing-Schlüssel holen: %w", err)
	}
	var xd xwingDok
	if err := snap.DataTo(&xd); err != nil {
		return nil, fmt.Errorf("X-Wing-Schlüssel holen: %w", err)
	}
	return xd.Chiffrat, nil
}
