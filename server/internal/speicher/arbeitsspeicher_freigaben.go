package speicher

import (
	"context"
	"slices"
	"time"
)

// Freigaben im Arbeitsspeicher (siehe freigaben.go).

type aFreigabe struct {
	Freigabe
	pruefsumme []byte
	umschlaege map[string]Umschlag // umschlagSchluessel → Umschlag
	ops        []Operation         // Operation n an Stelle n-1
	opNummer   map[string]int64    // Operation-ID → Nummer
}

func kopiereUmschlag(u Umschlag) Umschlag {
	u.Inhalt, u.Signatur = slices.Clone(u.Inhalt), slices.Clone(u.Signatur)
	return u
}

func (f *aFreigabe) stand() Freigabe {
	return Freigabe{ID: f.ID, Mitglieder: slices.Clone(f.Mitglieder), LetzteNummer: f.LetzteNummer}
}

// anhaengen hängt op an; der Aufrufer hat darfAnhaengen geprüft.
func (f *aFreigabe) anhaengen(absender string, op NeueOperation, jetzt time.Time) int64 {
	f.LetzteNummer++
	f.ops = append(f.ops, Operation{Nummer: f.LetzteNummer, ID: op.ID, Absender: absender, Chiffrat: slices.Clone(op.Chiffrat), Zeitpunkt: jetzt})
	f.opNummer[op.ID] = f.LetzteNummer
	return f.LetzteNummer
}

// freigabenZahl zählt die Freigaben, in denen kontoID Mitglied ist.
func (a *Arbeitsspeicher) freigabenZahl(kontoID string) int {
	n := 0
	for _, f := range a.freigaben {
		if slices.Contains(f.Mitglieder, kontoID) {
			n++
		}
	}
	return n
}

// freigabe liefert die Freigabe als *Freigabe für die Entscheidungen (nil =
// gibt es nicht).
func (a *Arbeitsspeicher) freigabe(id string) (*aFreigabe, *Freigabe) {
	f, ok := a.freigaben[id]
	if !ok {
		return nil, nil
	}
	return f, &f.Freigabe
}

func (a *Arbeitsspeicher) FreigabeAnlegen(_ context.Context, n NeueFreigabe, jetzt time.Time) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	var alt []byte
	if f, ok := a.freigaben[n.ID]; ok {
		alt = f.pruefsumme
	}
	zahlen := make([]int, len(n.Mitglieder))
	for i, k := range n.Mitglieder {
		zahlen[i] = a.freigabenZahl(k)
	}
	if schonDa, err := darfAnlegen(alt, n, zahlen); schonDa || err != nil {
		return err
	}
	f := &aFreigabe{
		Freigabe:   Freigabe{ID: n.ID, Mitglieder: slices.Clone(n.Mitglieder)},
		pruefsumme: slices.Clone(n.Pruefsumme),
		umschlaege: map[string]Umschlag{},
		opNummer:   map[string]int64{},
	}
	for _, u := range n.Umschlaege {
		f.umschlaege[umschlagSchluessel(u)] = kopiereUmschlag(u)
	}
	f.anhaengen(n.Mitglieder[0], n.Erste, jetzt)
	a.freigaben[n.ID] = f
	return nil
}

func (a *Arbeitsspeicher) FreigabenVon(_ context.Context, kontoID string) ([]Freigabe, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	var liste []Freigabe
	for _, f := range a.freigaben {
		if slices.Contains(f.Mitglieder, kontoID) {
			liste = append(liste, f.stand())
		}
	}
	slices.SortFunc(liste, func(x, y Freigabe) int {
		if x.ID < y.ID {
			return -1
		}
		return 1
	})
	return liste, nil
}

func (a *Arbeitsspeicher) MitgliedHinzufuegen(_ context.Context, freigabeID, absender, kontoID string, u Umschlag, op NeueOperation, jetzt time.Time) (int64, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	f, stand := a.freigabe(freigabeID)
	if err := pruefeMitglied(stand, absender); err != nil {
		return 0, err
	}
	if nr, ok := f.opNummer[op.ID]; ok {
		return wiederholung(f.ops[nr-1], absender, op)
	}
	if err := darfAufnehmen(stand, absender, kontoID, a.freigabenZahl(kontoID)); err != nil {
		return 0, err
	}
	f.Mitglieder = append(f.Mitglieder, kontoID)
	f.umschlaege[umschlagSchluessel(u)] = kopiereUmschlag(u)
	return f.anhaengen(absender, op, jetzt), nil
}

func (a *Arbeitsspeicher) UmschlagAblegen(_ context.Context, freigabeID string, u Umschlag) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	f, stand := a.freigabe(freigabeID)
	var alt *Umschlag
	if f != nil {
		if v, ok := f.umschlaege[umschlagSchluessel(u)]; ok {
			alt = &v
		}
	}
	if schonDa, err := darfUmschlagAblegen(stand, u, alt); schonDa || err != nil {
		return err
	}
	f.umschlaege[umschlagSchluessel(u)] = kopiereUmschlag(u)
	return nil
}

func (a *Arbeitsspeicher) UmschlaegeFuer(_ context.Context, freigabeID, kontoID string) ([]Umschlag, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	f, stand := a.freigabe(freigabeID)
	if err := pruefeMitglied(stand, kontoID); err != nil {
		return nil, err
	}
	var liste []Umschlag
	for _, u := range f.umschlaege {
		if u.Empfaenger == kontoID {
			liste = append(liste, kopiereUmschlag(u))
		}
	}
	slices.SortFunc(liste, func(x, y Umschlag) int {
		if umschlagSchluessel(x) < umschlagSchluessel(y) {
			return -1
		}
		return 1
	})
	return liste, nil
}

func (a *Arbeitsspeicher) OperationAnhaengen(_ context.Context, freigabeID, absender string, op NeueOperation, jetzt time.Time) (int64, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	f, stand := a.freigabe(freigabeID)
	if err := pruefeMitglied(stand, absender); err != nil {
		return 0, err
	}
	if nr, ok := f.opNummer[op.ID]; ok {
		return wiederholung(f.ops[nr-1], absender, op)
	}
	if err := darfAnhaengen(stand, absender); err != nil {
		return 0, err
	}
	return f.anhaengen(absender, op, jetzt), nil
}

func (a *Arbeitsspeicher) OperationenHolen(_ context.Context, freigabeID, kontoID string, ab int64, max int) ([]Operation, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	f, stand := a.freigabe(freigabeID)
	if err := pruefeMitglied(stand, kontoID); err != nil {
		return nil, err
	}
	var liste []Operation
	for _, o := range f.ops {
		if o.Nummer >= ab && len(liste) < max {
			o.Chiffrat = slices.Clone(o.Chiffrat)
			liste = append(liste, o)
		}
	}
	return liste, nil
}

// freigabenVerlassen nimmt kontoID aus allen Freigaben und löscht seine
// Umschläge; eine Freigabe ohne Mitglieder verschwindet ganz (E-B3-9). Die
// Operationen des Kontos bleiben.
func (a *Arbeitsspeicher) freigabenVerlassen(kontoID string) {
	for id, f := range a.freigaben {
		if !slices.Contains(f.Mitglieder, kontoID) {
			continue
		}
		f.Mitglieder = slices.DeleteFunc(f.Mitglieder, func(k string) bool { return k == kontoID })
		if len(f.Mitglieder) == 0 {
			delete(a.freigaben, id)
			continue
		}
		for s, u := range f.umschlaege {
			if u.Empfaenger == kontoID {
				delete(f.umschlaege, s)
			}
		}
	}
}
