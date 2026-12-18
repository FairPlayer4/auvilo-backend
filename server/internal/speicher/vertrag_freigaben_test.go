package speicher

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"slices"
	"sync"
	"testing"
)

// Vertrag für Freigaben (freigaben.go), für beide Umsetzungen (aufgerufen aus
// pruefeVertrag). Der Speicher prüft keine Signaturen und kennt keine Konten:
// Konto-IDs sind hier beliebige Texte.
func pruefeFreigabenVertrag(t *testing.T, neu func(t *testing.T) Speicher) {
	ctx := context.Background()
	muss := func(t *testing.T, err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	umschlag := func(empfaenger, absender string, stufe int32) Umschlag {
		return Umschlag{
			Version: 1, Empfaenger: empfaenger, Absender: absender, Stufe: stufe,
			Inhalt:   fmt.Appendf(nil, "umschlag-%s-%d", empfaenger, stufe),
			Signatur: fmt.Appendf(nil, "signatur-%s-%d", empfaenger, stufe),
		}
	}
	op := func(id string) NeueOperation {
		return NeueOperation{ID: id, Chiffrat: []byte("chiffrat-" + id)}
	}
	// freigabe: Mitglieder mit je einem Umschlag (Stufe 2) vom ersten.
	freigabe := func(id string, mitglieder ...string) NeueFreigabe {
		n := NeueFreigabe{ID: id, Mitglieder: mitglieder, Erste: op(id + "-op1"), Pruefsumme: []byte("summe-" + id)}
		for _, m := range mitglieder {
			n.Umschlaege = append(n.Umschlaege, umschlag(m, mitglieder[0], 2))
		}
		return n
	}
	anlegen := func(t *testing.T, s Speicher, id string, mitglieder ...string) {
		t.Helper()
		muss(t, s.FreigabeAnlegen(ctx, freigabe(id, mitglieder...), t0))
	}
	// opsPruefen vergleicht das Log mit erwarteten Operation-IDs (Nummer 1, 2, …).
	opsPruefen := func(t *testing.T, s Speicher, freigabeID, leser string, ids ...string) {
		t.Helper()
		liste, err := s.OperationenHolen(ctx, freigabeID, leser, 1, 1000)
		muss(t, err)
		var hat []string
		for i, o := range liste {
			hat = append(hat, o.ID)
			if o.Nummer != int64(i+1) || !bytes.Equal(o.Chiffrat, op(o.ID).Chiffrat) || !o.Zeitpunkt.Equal(t0) {
				t.Errorf("Operation %d = %+v", i+1, o)
			}
		}
		if !slices.Equal(hat, ids) {
			t.Errorf("Log = %v, erwartet %v", hat, ids)
		}
	}
	// umschlaegePruefen vergleicht die Umschläge für leser (je Stufe).
	umschlaegePruefen := func(t *testing.T, s Speicher, freigabeID, leser string, stufen ...int32) {
		t.Helper()
		liste, err := s.UmschlaegeFuer(ctx, freigabeID, leser)
		muss(t, err)
		var hat []int32
		for _, u := range liste {
			hat = append(hat, u.Stufe)
			w := umschlag(leser, u.Absender, u.Stufe)
			if u.Empfaenger != leser || u.Version != 1 || !bytes.Equal(u.Inhalt, w.Inhalt) || !bytes.Equal(u.Signatur, w.Signatur) {
				t.Errorf("Umschlag = %+v", u)
			}
		}
		slices.Sort(hat)
		if !slices.Equal(hat, stufen) {
			t.Errorf("Umschläge für %s mit Stufen %v, erwartet %v", leser, hat, stufen)
		}
	}
	// mitglieder liefert die Mitglieder laut FreigabenVon(leser).
	mitglieder := func(t *testing.T, s Speicher, freigabeID, leser string) []string {
		t.Helper()
		liste, err := s.FreigabenVon(ctx, leser)
		muss(t, err)
		for _, f := range liste {
			if f.ID == freigabeID {
				return f.Mitglieder
			}
		}
		return nil
	}

	t.Run("Freigabe: anlegen, auflisten, Umschläge und Log lesen", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		for _, k := range []string{"a", "b"} {
			liste, err := s.FreigabenVon(ctx, k)
			muss(t, err)
			if len(liste) != 1 || liste[0].ID != "f1" || !slices.Equal(liste[0].Mitglieder, []string{"a", "b"}) || liste[0].LetzteNummer != 1 {
				t.Errorf("FreigabenVon(%s) = %+v", k, liste)
			}
			umschlaegePruefen(t, s, "f1", k, 2)
		}
		opsPruefen(t, s, "f1", "b", "f1-op1")
		liste, err := s.OperationenHolen(ctx, "f1", "a", 1, 10)
		muss(t, err)
		if liste[0].Absender != "a" {
			t.Errorf("Absender der ersten Operation = %q, erwartet das erste Mitglied", liste[0].Absender)
		}
	})

	t.Run("Freigabe: Konto ohne Freigaben bekommt eine leere Liste", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a")
		if liste, err := s.FreigabenVon(ctx, "c"); err != nil || len(liste) != 0 {
			t.Errorf("FreigabenVon = %v, %v; erwartet leer", liste, err)
		}
	})

	t.Run("Freigabe: Anlegen wiederholen ändert nichts", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		anlegen(t, s, "f1", "a", "b")
		opsPruefen(t, s, "f1", "a", "f1-op1")
		umschlaegePruefen(t, s, "f1", "b", 2)
	})

	// KRITISCH: Eine vergebene ID mit anderem Inhalt überschreibt nichts,
	// sonst könnte ein Mitglied eine fremde Freigabe kapern.
	t.Run("Freigabe: lehnt vergebene ID mit anderem Inhalt ab und behält die alte", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		fremd := freigabe("f1", "c")
		fremd.Pruefsumme = []byte("andere")
		if err := s.FreigabeAnlegen(ctx, fremd, t0); !errors.Is(err, ErrVergeben) {
			t.Fatalf("Fehler = %v, erwartet ErrVergeben", err)
		}
		if m := mitglieder(t, s, "f1", "a"); !slices.Equal(m, []string{"a", "b"}) {
			t.Errorf("Mitglieder = %v", m)
		}
		if liste, _ := s.FreigabenVon(ctx, "c"); len(liste) != 0 {
			t.Errorf("c ist in %v", liste)
		}
	})

	// KRITISCH: Nicht-Mitglieder kommen an nichts heran und erfahren nicht,
	// ob es die Freigabe gibt (gleicher Fehler wie für eine unbekannte).
	for _, freigabeID := range []string{"f1", "unbekannt"} {
		for _, fall := range []struct {
			name string
			tu   func(s Speicher) error
		}{
			{"Umschläge holen", func(s Speicher) error { _, err := s.UmschlaegeFuer(ctx, freigabeID, "c"); return err }},
			{"Operationen holen", func(s Speicher) error {
				_, err := s.OperationenHolen(ctx, freigabeID, "c", 1, 10)
				return err
			}},
			{"Operation anhängen", func(s Speicher) error {
				_, err := s.OperationAnhaengen(ctx, freigabeID, "c", op("op-c"), t0)
				return err
			}},
			{"Mitglied aufnehmen", func(s Speicher) error {
				_, err := s.MitgliedHinzufuegen(ctx, freigabeID, "c", "d", umschlag("d", "c", 2), op("op-c"), t0)
				return err
			}},
			{"sich selbst aufnehmen", func(s Speicher) error {
				_, err := s.MitgliedHinzufuegen(ctx, freigabeID, "c", "c", umschlag("c", "c", 2), op("op-c"), t0)
				return err
			}},
			{"Umschlag ablegen", func(s Speicher) error { return s.UmschlagAblegen(ctx, freigabeID, umschlag("a", "c", 1)) }},
		} {
			t.Run(fmt.Sprintf("Freigabe %s: lehnt %s durch Nicht-Mitglied ab", freigabeID, fall.name), func(t *testing.T) {
				s := neu(t)
				anlegen(t, s, "f1", "a", "b")
				if err := fall.tu(s); !errors.Is(err, ErrNichtGefunden) {
					t.Fatalf("Fehler = %v, erwartet ErrNichtGefunden", err)
				}
				opsPruefen(t, s, "f1", "a", "f1-op1")
				umschlaegePruefen(t, s, "f1", "a", 2)
				if m := mitglieder(t, s, "f1", "a"); !slices.Equal(m, []string{"a", "b"}) {
					t.Errorf("Mitglieder = %v", m)
				}
			})
		}
	}

	t.Run("Operation: anhängen vergibt fortlaufende Nummern", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		for i, absender := range []string{"b", "a"} {
			nr, err := s.OperationAnhaengen(ctx, "f1", absender, op(fmt.Sprint("op", i+2)), t0)
			muss(t, err)
			if nr != int64(i+2) {
				t.Errorf("Nummer = %d, erwartet %d", nr, i+2)
			}
		}
		opsPruefen(t, s, "f1", "a", "f1-op1", "op2", "op3")
		liste, err := s.FreigabenVon(ctx, "b")
		muss(t, err)
		if liste[0].LetzteNummer != 3 {
			t.Errorf("LetzteNummer = %d, erwartet 3", liste[0].LetzteNummer)
		}
	})

	t.Run("Operation: holen ab einer Nummer, höchstens max", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a")
		for i := 2; i <= 5; i++ {
			_, err := s.OperationAnhaengen(ctx, "f1", "a", op(fmt.Sprint("op", i)), t0)
			muss(t, err)
		}
		liste, err := s.OperationenHolen(ctx, "f1", "a", 3, 2)
		muss(t, err)
		if len(liste) != 2 || liste[0].Nummer != 3 || liste[1].Nummer != 4 {
			t.Errorf("ab 3, höchstens 2 = %+v", liste)
		}
		if liste, err := s.OperationenHolen(ctx, "f1", "a", 6, 10); err != nil || len(liste) != 0 {
			t.Errorf("ab 6 = %v, %v; erwartet leer", liste, err)
		}
	})

	t.Run("Operation: Wiederholung liefert dieselbe Nummer und hängt nichts an", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		erst, err := s.OperationAnhaengen(ctx, "f1", "b", op("op2"), t0)
		muss(t, err)
		_, err = s.OperationAnhaengen(ctx, "f1", "a", op("op3"), t0)
		muss(t, err)
		nochmal, err := s.OperationAnhaengen(ctx, "f1", "b", op("op2"), t0)
		muss(t, err)
		if nochmal != erst {
			t.Errorf("Wiederholung = %d, erwartet %d", nochmal, erst)
		}
		opsPruefen(t, s, "f1", "a", "f1-op1", "op2", "op3")
	})

	// KRITISCH: Eine vergebene Operation-ID ersetzt nichts im Log.
	for _, fall := range []struct {
		name     string
		absender string
		chiffrat string
	}{
		{"anderem Chiffrat", "b", "anderes"},
		{"anderem Absender", "a", "chiffrat-op2"},
	} {
		t.Run("Operation: lehnt vergebene ID mit "+fall.name+" ab", func(t *testing.T) {
			s := neu(t)
			anlegen(t, s, "f1", "a", "b")
			_, err := s.OperationAnhaengen(ctx, "f1", "b", op("op2"), t0)
			muss(t, err)
			_, err = s.OperationAnhaengen(ctx, "f1", fall.absender, NeueOperation{ID: "op2", Chiffrat: []byte(fall.chiffrat)}, t0)
			if !errors.Is(err, ErrVergeben) {
				t.Fatalf("Fehler = %v, erwartet ErrVergeben", err)
			}
			opsPruefen(t, s, "f1", "a", "f1-op1", "op2")
		})
	}

	// KRITISCH: Gleichzeitige Operationen bekommen verschiedene Nummern, und
	// keine geht verloren.
	t.Run("Operation: gleichzeitig anhängen, jede Nummer genau einmal", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		const anzahl = 6
		var wg sync.WaitGroup
		nummern := make([]int64, anzahl)
		fehler := make([]error, anzahl)
		for i := range anzahl {
			wg.Add(1)
			go func() {
				defer wg.Done()
				nummern[i], fehler[i] = s.OperationAnhaengen(ctx, "f1", []string{"a", "b"}[i%2], op(fmt.Sprint("op-", i)), t0)
			}()
		}
		wg.Wait()
		for _, err := range fehler {
			muss(t, err)
		}
		slices.Sort(nummern)
		for i, n := range nummern {
			if n != int64(i+2) {
				t.Fatalf("Nummern = %v, erwartet 2 bis %d", nummern, anzahl+1)
			}
		}
		liste, err := s.OperationenHolen(ctx, "f1", "a", 1, 100)
		muss(t, err)
		if len(liste) != anzahl+1 {
			t.Errorf("Log hat %d Operationen, erwartet %d", len(liste), anzahl+1)
		}
	})

	t.Run("Mitglied: aufnehmen gibt Zugang zu Umschlag und Log", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		nr, err := s.MitgliedHinzufuegen(ctx, "f1", "b", "c", umschlag("c", "b", 2), op("op2"), t0)
		muss(t, err)
		if nr != 2 {
			t.Errorf("Nummer = %d, erwartet 2", nr)
		}
		if m := mitglieder(t, s, "f1", "c"); !slices.Equal(m, []string{"a", "b", "c"}) {
			t.Errorf("Mitglieder = %v", m)
		}
		umschlaegePruefen(t, s, "f1", "c", 2)
		opsPruefen(t, s, "f1", "c", "f1-op1", "op2")
	})

	t.Run("Mitglied: Wiederholung liefert dieselbe Nummer", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a")
		_, err := s.MitgliedHinzufuegen(ctx, "f1", "a", "c", umschlag("c", "a", 2), op("op2"), t0)
		muss(t, err)
		nr, err := s.MitgliedHinzufuegen(ctx, "f1", "a", "c", umschlag("c", "a", 2), op("op2"), t0)
		muss(t, err)
		if nr != 2 {
			t.Errorf("Nummer = %d, erwartet 2", nr)
		}
		opsPruefen(t, s, "f1", "a", "f1-op1", "op2")
	})

	t.Run("Mitglied: lehnt ein schon vorhandenes Mitglied ab", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		_, err := s.MitgliedHinzufuegen(ctx, "f1", "a", "b", umschlag("b", "a", 1), op("op2"), t0)
		if !errors.Is(err, ErrVergeben) {
			t.Fatalf("Fehler = %v, erwartet ErrVergeben", err)
		}
		opsPruefen(t, s, "f1", "a", "f1-op1")
		umschlaegePruefen(t, s, "f1", "b", 2)
	})

	// KRITISCH (ID8): höchstens MaxMitglieder je Freigabe.
	t.Run("Mitglied: lehnt Aufnahme über MaxMitglieder ab", func(t *testing.T) {
		s := neu(t)
		var alle []string
		for i := range MaxMitglieder {
			alle = append(alle, fmt.Sprint("m", i))
		}
		anlegen(t, s, "f1", alle...)
		_, err := s.MitgliedHinzufuegen(ctx, "f1", "m0", "neu", umschlag("neu", "m0", 2), op("op2"), t0)
		if !errors.Is(err, ErrZuVieleMitglieder) {
			t.Fatalf("Fehler = %v, erwartet ErrZuVieleMitglieder", err)
		}
		if liste, _ := s.FreigabenVon(ctx, "neu"); len(liste) != 0 {
			t.Errorf("neu ist in %v", liste)
		}
		zuViele := freigabe("f2", append(alle, "neu")...)
		if err := s.FreigabeAnlegen(ctx, zuViele, t0); !errors.Is(err, ErrZuVieleMitglieder) {
			t.Errorf("Anlegen mit %d: Fehler = %v, erwartet ErrZuVieleMitglieder", len(zuViele.Mitglieder), err)
		}
	})

	// KRITISCH (ID8): Ein Konto ist in höchstens MaxFreigabenJeKonto
	// Freigaben, auch wenn andere es einladen.
	t.Run("Freigabe: lehnt Konto in mehr als MaxFreigabenJeKonto Freigaben ab", func(t *testing.T) {
		s := neu(t)
		for i := range MaxFreigabenJeKonto {
			anlegen(t, s, fmt.Sprint("f", i), "voll")
		}
		anlegen(t, s, "andere", "a")
		if err := s.FreigabeAnlegen(ctx, freigabe("neu", "a", "voll"), t0); !errors.Is(err, ErrZuVieleFreigaben) {
			t.Errorf("Anlegen: Fehler = %v, erwartet ErrZuVieleFreigaben", err)
		}
		if err := s.FreigabeAnlegen(ctx, freigabe("neu", "voll"), t0); !errors.Is(err, ErrZuVieleFreigaben) {
			t.Errorf("Anlegen durch voll: Fehler = %v, erwartet ErrZuVieleFreigaben", err)
		}
		_, err := s.MitgliedHinzufuegen(ctx, "andere", "a", "voll", umschlag("voll", "a", 2), op("op2"), t0)
		if !errors.Is(err, ErrZuVieleFreigaben) {
			t.Errorf("Aufnehmen: Fehler = %v, erwartet ErrZuVieleFreigaben", err)
		}
		if liste, _ := s.FreigabenVon(ctx, "voll"); len(liste) != MaxFreigabenJeKonto {
			t.Errorf("voll ist in %d Freigaben", len(liste))
		}
	})

	t.Run("Umschlag: weiteren ablegen, auch wiederholt", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		muss(t, s.UmschlagAblegen(ctx, "f1", umschlag("b", "a", 1)))
		muss(t, s.UmschlagAblegen(ctx, "f1", umschlag("b", "a", 1)))
		umschlaegePruefen(t, s, "f1", "b", 1, 2)
		umschlaegePruefen(t, s, "f1", "a", 2)
	})

	// KRITISCH: Ein Umschlag wird nie ersetzt; sonst könnte ein Mitglied einem
	// anderen einen falschen Schlüssel unterschieben.
	t.Run("Umschlag: lehnt anderen Inhalt an derselben Stelle ab", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		anders := umschlag("b", "b", 2)
		anders.Inhalt = []byte("anders")
		if err := s.UmschlagAblegen(ctx, "f1", anders); !errors.Is(err, ErrVergeben) {
			t.Fatalf("Fehler = %v, erwartet ErrVergeben", err)
		}
		umschlaegePruefen(t, s, "f1", "b", 2)
	})

	t.Run("Umschlag: lehnt Empfänger ab, der nicht Mitglied ist", func(t *testing.T) {
		s := neu(t)
		anlegen(t, s, "f1", "a", "b")
		if err := s.UmschlagAblegen(ctx, "f1", umschlag("c", "a", 2)); !errors.Is(err, ErrNichtGefunden) {
			t.Fatalf("Fehler = %v, erwartet ErrNichtGefunden", err)
		}
		_, err := s.MitgliedHinzufuegen(ctx, "f1", "a", "c", umschlag("c", "a", 1), op("op2"), t0)
		muss(t, err)
		umschlaegePruefen(t, s, "f1", "c", 1)
	})

	// KRITISCH (E-B3-9): Konto entfernen nimmt es aus allen Freigaben und
	// löscht seine Umschläge; eine Freigabe ohne Mitglieder verschwindet. Die
	// Operationen des Kontos bleiben für die anderen lesbar.
	t.Run("Entfernen nimmt das Konto aus seinen Freigaben und nur daraus", func(t *testing.T) {
		s := neu(t)
		a, err := s.Anmelden(ctx, "kennung-a", geraet("geraet-a", 0), sitzung("hash-a"))
		muss(t, err)
		ka := a.KontoID
		anlegen(t, s, "geteilt", ka, "b")
		anlegen(t, s, "allein", ka)
		anlegen(t, s, "fremd", "b", "c")
		_, err = s.OperationAnhaengen(ctx, "geteilt", ka, op("von-a"), t0)
		muss(t, err)
		muss(t, s.UmschlagAblegen(ctx, "geteilt", umschlag(ka, "b", 1)))
		_, err = s.LoeschungBeantragen(ctx, ka, t0)
		muss(t, err)
		muss(t, s.KontoEntfernen(ctx, ka, t0))

		if liste, err := s.FreigabenVon(ctx, ka); err != nil || len(liste) != 0 {
			t.Errorf("FreigabenVon(a) = %v, %v; erwartet leer", liste, err)
		}
		if m := mitglieder(t, s, "geteilt", "b"); !slices.Equal(m, []string{"b"}) {
			t.Errorf("Mitglieder = %v, erwartet nur b", m)
		}
		opsPruefen(t, s, "geteilt", "b", "geteilt-op1", "von-a")
		umschlaegePruefen(t, s, "geteilt", "b", 2)
		if m := mitglieder(t, s, "fremd", "c"); !slices.Equal(m, []string{"b", "c"}) {
			t.Errorf("fremde Freigabe: Mitglieder = %v", m)
		}
		// Die Umschläge von a sind weg: Neu aufgenommen sieht es nur den neuen.
		_, err = s.MitgliedHinzufuegen(ctx, "geteilt", "b", ka, umschlag(ka, "b", 3), op("wieder-a"), t0)
		muss(t, err)
		umschlaegePruefen(t, s, "geteilt", ka, 3)
		// Die Freigabe ohne Mitglieder ist ganz weg: Ihre ID ist wieder frei.
		neuAllein := freigabe("allein", "b")
		muss(t, s.FreigabeAnlegen(ctx, neuAllein, t0))
		opsPruefen(t, s, "allein", "b", "allein-op1")
	})
}
