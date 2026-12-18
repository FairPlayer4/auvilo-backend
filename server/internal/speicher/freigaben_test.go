package speicher

import (
	"errors"
	"fmt"
	"testing"
)

// Die Entscheidungen für Freigaben an den Grenzen. Der Vertragstest prüft
// sie für beide Umsetzungen, aber nicht mit 10.000 Operationen.

func mitgliederListe(n int) []string {
	var l []string
	for i := range n {
		l = append(l, fmt.Sprint("m", i))
	}
	return l
}

func TestDarfAnhaengen(t *testing.T) {
	for _, fall := range []struct {
		name     string
		f        *Freigabe
		absender string
		wantErr  error
	}{
		{"Mitglied", &Freigabe{Mitglieder: []string{"a", "b"}, LetzteNummer: 5}, "b", nil},
		{"letzte erlaubte Operation", &Freigabe{Mitglieder: []string{"a"}, LetzteNummer: MaxOperationen - 1}, "a", nil},
		{"lehnt Operation über der Grenze ab", &Freigabe{Mitglieder: []string{"a"}, LetzteNummer: MaxOperationen}, "a", ErrFreigabeVoll},
		{"lehnt Nicht-Mitglied ab", &Freigabe{Mitglieder: []string{"a"}, LetzteNummer: 1}, "c", ErrNichtGefunden},
		{"lehnt unbekannte Freigabe ab", nil, "a", ErrNichtGefunden},
	} {
		t.Run(fall.name, func(t *testing.T) {
			if err := darfAnhaengen(fall.f, fall.absender); !errors.Is(err, fall.wantErr) {
				t.Errorf("Fehler = %v, erwartet %v", err, fall.wantErr)
			}
		})
	}
}

func TestDarfAufnehmen(t *testing.T) {
	for _, fall := range []struct {
		name      string
		f         *Freigabe
		absender  string
		konto     string
		freigaben int
		wantErr   error
	}{
		{"neues Mitglied", &Freigabe{Mitglieder: []string{"a"}}, "a", "c", 0, nil},
		{"bis zur Grenze der Mitglieder", &Freigabe{Mitglieder: mitgliederListe(MaxMitglieder - 1)}, "m0", "neu", 0, nil},
		{"lehnt Mitglied über der Grenze ab", &Freigabe{Mitglieder: mitgliederListe(MaxMitglieder)}, "m0", "neu", 0, ErrZuVieleMitglieder},
		{"Konto bis zur Grenze der Freigaben", &Freigabe{Mitglieder: []string{"a"}}, "a", "c", MaxFreigabenJeKonto - 1, nil},
		{"lehnt Konto mit zu vielen Freigaben ab", &Freigabe{Mitglieder: []string{"a"}}, "a", "c", MaxFreigabenJeKonto, ErrZuVieleFreigaben},
		{"lehnt vorhandenes Mitglied ab", &Freigabe{Mitglieder: []string{"a", "c"}}, "a", "c", 0, ErrVergeben},
		{"lehnt Absender ab, der nicht Mitglied ist", &Freigabe{Mitglieder: []string{"a"}}, "b", "c", 0, ErrNichtGefunden},
		{"lehnt volle Freigabe ab", &Freigabe{Mitglieder: []string{"a"}, LetzteNummer: MaxOperationen}, "a", "c", 0, ErrFreigabeVoll},
	} {
		t.Run(fall.name, func(t *testing.T) {
			if err := darfAufnehmen(fall.f, fall.absender, fall.konto, fall.freigaben); !errors.Is(err, fall.wantErr) {
				t.Errorf("Fehler = %v, erwartet %v", err, fall.wantErr)
			}
		})
	}
}

func TestDarfAnlegen(t *testing.T) {
	neu := func(n int) NeueFreigabe {
		return NeueFreigabe{Mitglieder: mitgliederListe(n), Pruefsumme: []byte("summe")}
	}
	for _, fall := range []struct {
		name      string
		alt       []byte
		f         NeueFreigabe
		freigaben []int
		schonDa   bool
		wantErr   error
	}{
		{"neue Freigabe", nil, neu(2), []int{0, 3}, false, nil},
		{"bis zur Grenze der Mitglieder", nil, neu(MaxMitglieder), nil, false, nil},
		{"lehnt zu viele Mitglieder ab", nil, neu(MaxMitglieder + 1), nil, false, ErrZuVieleMitglieder},
		{"Mitglied bis zur Grenze der Freigaben", nil, neu(2), []int{0, MaxFreigabenJeKonto - 1}, false, nil},
		{"lehnt Mitglied mit zu vielen Freigaben ab", nil, neu(2), []int{0, MaxFreigabenJeKonto}, false, ErrZuVieleFreigaben},
		{"Wiederholung mit gleicher Prüfsumme", []byte("summe"), neu(2), nil, true, nil},
		{"Wiederholung zählt keine Freigaben nach", []byte("summe"), neu(2), []int{MaxFreigabenJeKonto, MaxFreigabenJeKonto}, true, nil},
		{"lehnt vergebene ID ab", []byte("andere"), neu(2), nil, false, ErrVergeben},
		{"lehnt vergebene ID ohne Prüfsumme ab", []byte{}, neu(2), nil, false, ErrVergeben},
	} {
		t.Run(fall.name, func(t *testing.T) {
			schonDa, err := darfAnlegen(fall.alt, fall.f, fall.freigaben)
			if schonDa != fall.schonDa || !errors.Is(err, fall.wantErr) {
				t.Errorf("= %v, %v; erwartet %v, %v", schonDa, err, fall.schonDa, fall.wantErr)
			}
		})
	}
}
