package speicher

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"time"

	"cloud.google.com/go/firestore"
	"google.golang.org/api/iterator"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
)

// Freigaben in Firestore (siehe freigaben.go, docs/b3-entwurf.md):
//
//	freigaben/{Freigabe-ID}                        Mitglieder, letzte Nummer
//	freigaben/{Freigabe-ID}/umschlaege/{v_k_s}     je Version, Empfänger, Stufe
//	freigaben/{Freigabe-ID}/log/{Nummer}           Operationen
//
// Abfragen nach "mitglieder" (array-contains) und nach "operation_id" bzw.
// "empfaenger" in den Untersammlungen nutzen die automatischen Einzelfeld-
// Indizes; ein eigener Index ist nicht nötig.
const (
	sammlungFreigaben     = "freigaben"
	untersammlungUmschlag = "umschlaege"
	untersammlungOps      = "log"
)

type freigabeDok struct {
	Mitglieder   []string `firestore:"mitglieder"`
	LetzteNummer int64    `firestore:"letzte_nummer"`
	Pruefsumme   []byte   `firestore:"pruefsumme"`
}

type umschlagDok struct {
	Version    int32  `firestore:"version"`
	Empfaenger string `firestore:"empfaenger"`
	Absender   string `firestore:"absender"`
	Stufe      int32  `firestore:"stufe"`
	Inhalt     []byte `firestore:"inhalt"`
	Signatur   []byte `firestore:"signatur"`
}

type operationDok struct {
	Nummer    int64     `firestore:"nummer"`
	ID        string    `firestore:"operation_id"`
	Absender  string    `firestore:"absender"`
	Chiffrat  []byte    `firestore:"chiffrat"`
	Zeitpunkt time.Time `firestore:"zeitpunkt"`
}

func (f *Firestore) freigabeRef(id string) *firestore.DocumentRef {
	return f.c.Collection(sammlungFreigaben).Doc(id)
}

// leseFreigabe liest die Freigabe in der Transaktion (nil = gibt es nicht).
func leseFreigabe(tx *firestore.Transaction, ref *firestore.DocumentRef) (*Freigabe, *freigabeDok, error) {
	snap, err := tx.Get(ref)
	if nichtGefunden(err) {
		return nil, nil, nil
	}
	if err != nil {
		return nil, nil, err
	}
	var d freigabeDok
	if err := snap.DataTo(&d); err != nil {
		return nil, nil, err
	}
	return &Freigabe{ID: ref.ID, Mitglieder: d.Mitglieder, LetzteNummer: d.LetzteNummer}, &d, nil
}

// zaehleFreigaben zählt in der Transaktion die Freigaben eines Kontos, aber
// nur bis MaxFreigabenJeKonto (mehr muss niemand wissen).
func (f *Firestore) zaehleFreigaben(tx *firestore.Transaction, kontoID string) (int, error) {
	q := f.c.Collection(sammlungFreigaben).Where("mitglieder", "array-contains", kontoID).Select().Limit(MaxFreigabenJeKonto)
	snaps, err := tx.Documents(q).GetAll()
	return len(snaps), err
}

// vorhandeneOperation sucht in der Transaktion eine Operation mit dieser ID
// (nil = keine).
func (f *Firestore) vorhandeneOperation(tx *firestore.Transaction, freigabeID, opID string) (*Operation, error) {
	q := f.freigabeRef(freigabeID).Collection(untersammlungOps).Where("operation_id", "==", opID).Limit(1)
	snaps, err := tx.Documents(q).GetAll()
	if err != nil || len(snaps) == 0 {
		return nil, err
	}
	var d operationDok
	if err := snaps[0].DataTo(&d); err != nil {
		return nil, err
	}
	o := Operation(d)
	return &o, nil
}

func (f *Firestore) umschlagRef(freigabeID string, u Umschlag) *firestore.DocumentRef {
	return f.freigabeRef(freigabeID).Collection(untersammlungUmschlag).Doc(umschlagSchluessel(u))
}

// legeOperationAn schreibt Operation nummer ins Log. tx.Create schlägt fehl,
// wenn es die Nummer schon gibt; die Transaktion hat aber die Freigabe mit
// der letzten Nummer gelesen, sodass Firestore sie bei einem gleichzeitigen
// Anhängen ohnehin wiederholt.
func (f *Firestore) legeOperationAn(tx *firestore.Transaction, freigabeID string, nummer int64, absender string, op NeueOperation, jetzt time.Time) error {
	return tx.Create(f.freigabeRef(freigabeID).Collection(untersammlungOps).Doc(logDokID(nummer)), operationDok{
		Nummer: nummer, ID: op.ID, Absender: absender, Chiffrat: op.Chiffrat, Zeitpunkt: jetzt,
	})
}

// fehlerFreigabe hängt den Vorgang an technische Fehler; die Fehler aus
// freigaben.go bleiben erkennbar (errors.Is).
func fehlerFreigabe(was string, err error) error {
	for _, e := range []error{ErrNichtGefunden, ErrVergeben, ErrZuVieleMitglieder, ErrZuVieleFreigaben, ErrFreigabeVoll} {
		if errors.Is(err, e) {
			return err
		}
	}
	if status.Code(err) == codes.AlreadyExists {
		return ErrVergeben
	}
	if err != nil {
		return fmt.Errorf("%s: %w", was, err)
	}
	return nil
}

// FreigabeAnlegen erfüllt Speicher.FreigabeAnlegen in einer Transaktion.
func (f *Firestore) FreigabeAnlegen(ctx context.Context, n NeueFreigabe, jetzt time.Time) error {
	ref := f.freigabeRef(n.ID)
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		_, alt, err := leseFreigabe(tx, ref)
		if err != nil {
			return err
		}
		var altSumme []byte
		if alt != nil {
			altSumme = alt.Pruefsumme
			if altSumme == nil {
				altSumme = []byte{} // vorhanden, aber ohne Summe: nie gleich
			}
		}
		zahlen := make([]int, len(n.Mitglieder))
		if alt == nil {
			for i, k := range n.Mitglieder {
				if zahlen[i], err = f.zaehleFreigaben(tx, k); err != nil {
					return err
				}
			}
		}
		if schonDa, err := darfAnlegen(altSumme, n, zahlen); schonDa || err != nil {
			return err
		}
		if err := tx.Create(ref, freigabeDok{Mitglieder: n.Mitglieder, LetzteNummer: 1, Pruefsumme: n.Pruefsumme}); err != nil {
			return err
		}
		for _, u := range n.Umschlaege {
			if err := tx.Create(f.umschlagRef(n.ID, u), umschlagDok(u)); err != nil {
				return err
			}
		}
		return f.legeOperationAn(tx, n.ID, 1, n.Mitglieder[0], n.Erste, jetzt)
	})
	return fehlerFreigabe("Freigabe anlegen", err)
}

func (f *Firestore) FreigabenVon(ctx context.Context, kontoID string) ([]Freigabe, error) {
	snaps, err := f.c.Collection(sammlungFreigaben).Where("mitglieder", "array-contains", kontoID).Documents(ctx).GetAll()
	if err != nil {
		return nil, fmt.Errorf("Freigaben auflisten: %w", err)
	}
	liste := make([]Freigabe, 0, len(snaps))
	for _, s := range snaps {
		var d freigabeDok
		if err := s.DataTo(&d); err != nil {
			return nil, fmt.Errorf("Freigaben auflisten: %w", err)
		}
		liste = append(liste, Freigabe{ID: s.Ref.ID, Mitglieder: d.Mitglieder, LetzteNummer: d.LetzteNummer})
	}
	return liste, nil
}

func (f *Firestore) MitgliedHinzufuegen(ctx context.Context, freigabeID, absender, kontoID string, u Umschlag, op NeueOperation, jetzt time.Time) (int64, error) {
	ref := f.freigabeRef(freigabeID)
	var nummer int64
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		stand, _, err := leseFreigabe(tx, ref)
		if err != nil {
			return err
		}
		if err := pruefeMitglied(stand, absender); err != nil {
			return err
		}
		alt, err := f.vorhandeneOperation(tx, freigabeID, op.ID)
		if err != nil {
			return err
		}
		if alt != nil {
			nummer, err = wiederholung(*alt, absender, op)
			return err
		}
		zahl, err := f.zaehleFreigaben(tx, kontoID)
		if err != nil {
			return err
		}
		if err := darfAufnehmen(stand, absender, kontoID, zahl); err != nil {
			return err
		}
		nummer = stand.LetzteNummer + 1
		if err := tx.Update(ref, []firestore.Update{
			{Path: "mitglieder", Value: firestore.ArrayUnion(kontoID)},
			{Path: "letzte_nummer", Value: nummer},
		}); err != nil {
			return err
		}
		if err := tx.Set(f.umschlagRef(freigabeID, u), umschlagDok(u)); err != nil {
			return err
		}
		return f.legeOperationAn(tx, freigabeID, nummer, absender, op, jetzt)
	})
	return nummer, fehlerFreigabe("Mitglied hinzufügen", err)
}

func (f *Firestore) UmschlagAblegen(ctx context.Context, freigabeID string, u Umschlag) error {
	ref := f.freigabeRef(freigabeID)
	uref := f.umschlagRef(freigabeID, u)
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		stand, _, err := leseFreigabe(tx, ref)
		if err != nil {
			return err
		}
		var alt *Umschlag
		snap, err := tx.Get(uref)
		switch {
		case err == nil:
			var d umschlagDok
			if err := snap.DataTo(&d); err != nil {
				return err
			}
			v := Umschlag(d)
			alt = &v
		case !nichtGefunden(err):
			return err
		}
		if schonDa, err := darfUmschlagAblegen(stand, u, alt); schonDa || err != nil {
			return err
		}
		return tx.Create(uref, umschlagDok(u))
	})
	return fehlerFreigabe("Umschlag ablegen", err)
}

// mitgliedLesen prüft außerhalb einer Transaktion, dass kontoID Mitglied ist
// (für die lesenden Aufrufe).
func (f *Firestore) mitgliedLesen(ctx context.Context, freigabeID, kontoID string) error {
	snap, err := f.freigabeRef(freigabeID).Get(ctx)
	if nichtGefunden(err) {
		return ErrNichtGefunden
	}
	if err != nil {
		return err
	}
	var d freigabeDok
	if err := snap.DataTo(&d); err != nil {
		return err
	}
	return pruefeMitglied(&Freigabe{Mitglieder: d.Mitglieder}, kontoID)
}

func (f *Firestore) UmschlaegeFuer(ctx context.Context, freigabeID, kontoID string) ([]Umschlag, error) {
	if err := f.mitgliedLesen(ctx, freigabeID, kontoID); err != nil {
		return nil, fehlerFreigabe("Umschläge holen", err)
	}
	snaps, err := f.freigabeRef(freigabeID).Collection(untersammlungUmschlag).Where("empfaenger", "==", kontoID).Documents(ctx).GetAll()
	if err != nil {
		return nil, fmt.Errorf("Umschläge holen: %w", err)
	}
	var liste []Umschlag
	for _, s := range snaps {
		var d umschlagDok
		if err := s.DataTo(&d); err != nil {
			return nil, fmt.Errorf("Umschläge holen: %w", err)
		}
		liste = append(liste, Umschlag(d))
	}
	return liste, nil
}

func (f *Firestore) OperationAnhaengen(ctx context.Context, freigabeID, absender string, op NeueOperation, jetzt time.Time) (int64, error) {
	ref := f.freigabeRef(freigabeID)
	var nummer int64
	err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
		stand, _, err := leseFreigabe(tx, ref)
		if err != nil {
			return err
		}
		if err := pruefeMitglied(stand, absender); err != nil {
			return err
		}
		alt, err := f.vorhandeneOperation(tx, freigabeID, op.ID)
		if err != nil {
			return err
		}
		if alt != nil {
			nummer, err = wiederholung(*alt, absender, op)
			return err
		}
		if err := darfAnhaengen(stand, absender); err != nil {
			return err
		}
		nummer = stand.LetzteNummer + 1
		if err := tx.Update(ref, []firestore.Update{{Path: "letzte_nummer", Value: nummer}}); err != nil {
			return err
		}
		return f.legeOperationAn(tx, freigabeID, nummer, absender, op, jetzt)
	})
	return nummer, fehlerFreigabe("Operation anhängen", err)
}

func (f *Firestore) OperationenHolen(ctx context.Context, freigabeID, kontoID string, ab int64, max int) ([]Operation, error) {
	if err := f.mitgliedLesen(ctx, freigabeID, kontoID); err != nil {
		return nil, fehlerFreigabe("Operationen holen", err)
	}
	it := f.freigabeRef(freigabeID).Collection(untersammlungOps).Where("nummer", ">=", ab).OrderBy("nummer", firestore.Asc).Limit(max).Documents(ctx)
	defer it.Stop()
	var liste []Operation
	for {
		s, err := it.Next()
		if errors.Is(err, iterator.Done) {
			return liste, nil
		}
		if err != nil {
			return nil, fmt.Errorf("Operationen holen: %w", err)
		}
		var d operationDok
		if err := s.DataTo(&d); err != nil {
			return nil, fmt.Errorf("Operationen holen: %w", err)
		}
		liste = append(liste, Operation(d))
	}
}

// freigabenVerlassen nimmt das Konto aus allen Freigaben (E-B3-9, für
// KontoEntfernen): erst seine Umschläge löschen, dann aus den Mitgliedern
// nehmen. Ist es das letzte Mitglied, verschwindet die Freigabe samt Log und
// Umschlägen; das Dokument zuletzt, damit ein Abbruch nichts Verwaistes
// hinterlässt (beim nächsten Lauf findet die Abfrage es wieder). Sonst
// bleiben die Operationen des Kontos.
func (f *Firestore) freigabenVerlassen(ctx context.Context, kontoID string) error {
	snaps, err := f.c.Collection(sammlungFreigaben).Where("mitglieder", "array-contains", kontoID).Select("mitglieder").Documents(ctx).GetAll()
	if err != nil {
		return err
	}
	for _, s := range snaps {
		ref := s.Ref
		umschlaege := ref.Collection(untersammlungUmschlag)
		if err := f.loescheAlle(ctx, umschlaege.Where("empfaenger", "==", kontoID)); err != nil {
			return err
		}
		var letztes bool
		err := f.c.RunTransaction(ctx, func(_ context.Context, tx *firestore.Transaction) error {
			stand, _, err := leseFreigabe(tx, ref)
			if err != nil || stand == nil {
				return err
			}
			rest := slices.DeleteFunc(slices.Clone(stand.Mitglieder), func(k string) bool { return k == kontoID })
			letztes = len(rest) == 0
			if letztes {
				return nil // erst Log und Umschläge, siehe unten
			}
			return tx.Update(ref, []firestore.Update{{Path: "mitglieder", Value: firestore.ArrayRemove(kontoID)}})
		})
		if err != nil {
			return err
		}
		if !letztes {
			// Ein Umschlag, der gerade noch für das Konto abgelegt wurde.
			if err := f.loescheAlle(ctx, umschlaege.Where("empfaenger", "==", kontoID)); err != nil {
				return err
			}
			continue
		}
		// Nur das Konto selbst hätte noch Mitglieder aufnehmen können, und
		// seine Geräte sind gesperrt: Die Freigabe bleibt leer.
		if err := f.loescheAlle(ctx, ref.Collection(untersammlungOps).Query); err != nil {
			return err
		}
		if err := f.loescheAlle(ctx, umschlaege.Query); err != nil {
			return err
		}
		if _, err := ref.Delete(ctx); err != nil {
			return err
		}
	}
	return nil
}
