package speicher

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"sync"
	"testing"
)

// Vertrag für Bündel und Geräte-Log (personen.go), für beide Umsetzungen
// (aufgerufen aus pruefeVertrag).
func pruefePersonenVertrag(t *testing.T, neu func(t *testing.T) Speicher) {
	ctx := context.Background()
	muss := func(t *testing.T, err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	buendel := func(version int64) Buendel {
		return Buendel{Inhalt: fmt.Appendf(nil, "inhalt-%d", version), Signatur: fmt.Appendf(nil, "signatur-%d", version), Version: version}
	}
	eintrag := func(nummer int64) LogEintrag {
		return LogEintrag{Nummer: nummer, Inhalt: fmt.Appendf(nil, "inhalt-%d", nummer), Signatur: fmt.Appendf(nil, "signatur-%d", nummer)}
	}
	buendelPruefen := func(t *testing.T, s Speicher, kontoID string, version int64) {
		t.Helper()
		b, err := s.BuendelHolen(ctx, kontoID)
		muss(t, err)
		w := buendel(version)
		if b.Version != version || !bytes.Equal(b.Inhalt, w.Inhalt) || !bytes.Equal(b.Signatur, w.Signatur) {
			t.Errorf("Bündel = %+v, erwartet Version %d", b, version)
		}
	}
	logPruefen := func(t *testing.T, s Speicher, kontoID string, nummern ...int64) {
		t.Helper()
		liste, err := s.GeraeteLogHolen(ctx, kontoID, 1, MaxGeraeteLog)
		muss(t, err)
		if len(liste) != len(nummern) {
			t.Fatalf("Log hat %d Einträge, erwartet %v", len(liste), nummern)
		}
		for i, n := range nummern {
			w := eintrag(n)
			if liste[i].Nummer != n || !bytes.Equal(liste[i].Inhalt, w.Inhalt) || !bytes.Equal(liste[i].Signatur, w.Signatur) {
				t.Errorf("Eintrag %d = %+v, erwartet Nummer %d", i, liste[i], n)
			}
		}
	}

	t.Run("Bündel: erstes speichern und holen", func(t *testing.T) {
		s := neu(t)
		muss(t, s.BuendelSpeichern(ctx, "konto-a", buendel(1)))
		buendelPruefen(t, s, "konto-a", 1)
	})

	t.Run("Bündel: höhere Version ersetzt, auch mit Sprung", func(t *testing.T) {
		s := neu(t)
		muss(t, s.BuendelSpeichern(ctx, "konto-a", buendel(1)))
		muss(t, s.BuendelSpeichern(ctx, "konto-a", buendel(5)))
		buendelPruefen(t, s, "konto-a", 5)
	})

	// KRITISCH: Nie eine gleiche oder kleinere Version; das Bündel bleibt.
	for _, fall := range []struct {
		name    string
		version int64
	}{
		{"gleiche Version", 3},
		{"kleinere Version", 2},
		{"Version 0", 0},
		{"negative Version", -1},
	} {
		t.Run("Bündel: lehnt "+fall.name+" ab und behält das alte", func(t *testing.T) {
			s := neu(t)
			muss(t, s.BuendelSpeichern(ctx, "konto-a", buendel(3)))
			if err := s.BuendelSpeichern(ctx, "konto-a", buendel(fall.version)); !errors.Is(err, ErrBuendelVeraltet) {
				t.Fatalf("Fehler = %v, erwartet ErrBuendelVeraltet", err)
			}
			buendelPruefen(t, s, "konto-a", 3)
		})
	}

	t.Run("Bündel: lehnt Version 0 auch ohne gespeichertes ab", func(t *testing.T) {
		s := neu(t)
		if err := s.BuendelSpeichern(ctx, "konto-a", buendel(0)); !errors.Is(err, ErrBuendelVeraltet) {
			t.Fatalf("Fehler = %v, erwartet ErrBuendelVeraltet", err)
		}
		if _, err := s.BuendelHolen(ctx, "konto-a"); !errors.Is(err, ErrNichtGefunden) {
			t.Errorf("Holen danach: Fehler = %v, erwartet ErrNichtGefunden", err)
		}
	})

	t.Run("Bündel: holen ohne Bündel meldet nicht gefunden", func(t *testing.T) {
		s := neu(t)
		if _, err := s.BuendelHolen(ctx, "konto-a"); !errors.Is(err, ErrNichtGefunden) {
			t.Errorf("Fehler = %v, erwartet ErrNichtGefunden", err)
		}
	})

	t.Run("Bündel verschiedener Konten sind getrennt", func(t *testing.T) {
		s := neu(t)
		muss(t, s.BuendelSpeichern(ctx, "konto-a", buendel(4)))
		muss(t, s.BuendelSpeichern(ctx, "konto-b", buendel(1)))
		buendelPruefen(t, s, "konto-a", 4)
		buendelPruefen(t, s, "konto-b", 1)
	})

	t.Run("Geräte-Log: Einträge nacheinander anhängen und holen", func(t *testing.T) {
		s := neu(t)
		for n := int64(1); n <= 3; n++ {
			muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(n)))
		}
		logPruefen(t, s, "konto-a", 1, 2, 3)
	})

	t.Run("Geräte-Log: holen ab einer Nummer, höchstens max", func(t *testing.T) {
		s := neu(t)
		for n := int64(1); n <= 5; n++ {
			muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(n)))
		}
		liste, err := s.GeraeteLogHolen(ctx, "konto-a", 2, 3)
		muss(t, err)
		var nummern []int64
		for _, e := range liste {
			nummern = append(nummern, e.Nummer)
		}
		if fmt.Sprint(nummern) != "[2 3 4]" {
			t.Errorf("Nummern = %v, erwartet [2 3 4]", nummern)
		}
		if liste, err := s.GeraeteLogHolen(ctx, "konto-a", 6, 10); err != nil || len(liste) != 0 {
			t.Errorf("ab 6: %d Einträge, Fehler %v; erwartet keine", len(liste), err)
		}
	})

	t.Run("Geräte-Log: leeres Log ist kein Fehler", func(t *testing.T) {
		s := neu(t)
		logPruefen(t, s, "konto-a")
	})

	// KRITISCH: Keine Lücke, nichts doppelt, nichts überschrieben, nicht über
	// MaxGeraeteLog. Jeder Fall beginnt mit den Einträgen 1 und 2.
	for _, fall := range []struct {
		name    string
		nummer  int64
		wantErr error
	}{
		{"doppelte Nummer", 2, ErrLogNummer},
		{"überschreiben der ersten", 1, ErrLogNummer},
		{"Lücke", 4, ErrLogNummer},
		{"Nummer 0", 0, ErrLogNummer},
		{"negative Nummer", -1, ErrLogNummer},
		{"über der Grenze", MaxGeraeteLog + 1, ErrLogVoll},
	} {
		t.Run("Geräte-Log: lehnt "+fall.name+" ab und ändert nichts", func(t *testing.T) {
			s := neu(t)
			muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(1)))
			muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(2)))
			anders := eintrag(fall.nummer)
			anders.Inhalt = []byte("anders")
			if err := s.GeraeteLogAnhaengen(ctx, "konto-a", anders); !errors.Is(err, fall.wantErr) {
				t.Fatalf("Fehler = %v, erwartet %v", err, fall.wantErr)
			}
			logPruefen(t, s, "konto-a", 1, 2)
		})
	}

	t.Run("Geräte-Log: lehnt Nummer 2 in leerem Log ab", func(t *testing.T) {
		s := neu(t)
		if err := s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(2)); !errors.Is(err, ErrLogNummer) {
			t.Fatalf("Fehler = %v, erwartet ErrLogNummer", err)
		}
		logPruefen(t, s, "konto-a")
	})

	t.Run("Geräte-Logs verschiedener Konten sind getrennt", func(t *testing.T) {
		s := neu(t)
		muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(1)))
		muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(2)))
		// Konto b beginnt bei 1, unabhängig von Konto a.
		muss(t, s.GeraeteLogAnhaengen(ctx, "konto-b", eintrag(1)))
		logPruefen(t, s, "konto-a", 1, 2)
		logPruefen(t, s, "konto-b", 1)
	})

	// KRITISCH: Hängen mehrere Geräte gleichzeitig dieselbe Nummer an, gelingt
	// es genau einem; die anderen bekommen ErrLogNummer.
	t.Run("Geräte-Log: gleichzeitig dieselbe Nummer, genau einer gewinnt", func(t *testing.T) {
		s := neu(t)
		muss(t, s.GeraeteLogAnhaengen(ctx, "konto-a", eintrag(1)))
		const geraete = 4
		var wg sync.WaitGroup
		fehler := make([]error, geraete)
		for i := range geraete {
			wg.Add(1)
			go func() {
				defer wg.Done()
				e := eintrag(2)
				e.Inhalt = fmt.Appendf(nil, "geraet-%d", i)
				fehler[i] = s.GeraeteLogAnhaengen(ctx, "konto-a", e)
			}()
		}
		wg.Wait()
		gewinner := -1
		for i, err := range fehler {
			switch {
			case err == nil && gewinner >= 0:
				t.Fatalf("Gerät %d und %d haben beide Nummer 2 angehängt", gewinner, i)
			case err == nil:
				gewinner = i
			case !errors.Is(err, ErrLogNummer):
				t.Errorf("Gerät %d: Fehler = %v, erwartet ErrLogNummer", i, err)
			}
		}
		if gewinner < 0 {
			t.Fatal("niemand hat Nummer 2 angehängt")
		}
		liste, err := s.GeraeteLogHolen(ctx, "konto-a", 2, 10)
		muss(t, err)
		if len(liste) != 1 || string(liste[0].Inhalt) != fmt.Sprintf("geraet-%d", gewinner) {
			t.Errorf("Log ab 2 = %+v, erwartet nur den Eintrag von Gerät %d", liste, gewinner)
		}
	})

	// KRITISCH (E-B3-9): Konto entfernen löscht Bündel und Geräte-Log des
	// Kontos, und nur diese.
	t.Run("Entfernen löscht Bündel und Geräte-Log des Kontos und nur diese", func(t *testing.T) {
		s := neu(t)
		a, err := s.Anmelden(ctx, "kennung-a", geraet("geraet-a", 0), sitzung("hash-a"))
		muss(t, err)
		b, err := s.Anmelden(ctx, "kennung-b", geraet("geraet-b", 0), sitzung("hash-b"))
		muss(t, err)
		for _, k := range []string{a.KontoID, b.KontoID} {
			muss(t, s.BuendelSpeichern(ctx, k, buendel(1)))
			muss(t, s.GeraeteLogAnhaengen(ctx, k, eintrag(1)))
			muss(t, s.GeraeteLogAnhaengen(ctx, k, eintrag(2)))
		}
		_, err = s.LoeschungBeantragen(ctx, a.KontoID, t0)
		muss(t, err)
		muss(t, s.KontoEntfernen(ctx, a.KontoID, t0))

		if _, err := s.BuendelHolen(ctx, a.KontoID); !errors.Is(err, ErrNichtGefunden) {
			t.Errorf("Bündel von a: Fehler = %v, erwartet ErrNichtGefunden", err)
		}
		logPruefen(t, s, a.KontoID)
		buendelPruefen(t, s, b.KontoID, 1)
		logPruefen(t, s, b.KontoID, 1, 2)
	})

	xwingPruefen := func(t *testing.T, s Speicher, kontoID, erwartet string) {
		t.Helper()
		c, err := s.XwingSchluesselHolen(ctx, kontoID)
		muss(t, err)
		if string(c) != erwartet {
			t.Errorf("X-Wing-Schlüssel von %s = %q, erwartet %q", kontoID, c, erwartet)
		}
	}
	xwingFehlt := func(t *testing.T, s Speicher, kontoID string) {
		t.Helper()
		if _, err := s.XwingSchluesselHolen(ctx, kontoID); !errors.Is(err, ErrNichtGefunden) {
			t.Errorf("X-Wing-Schlüssel von %s: Fehler = %v, erwartet ErrNichtGefunden", kontoID, err)
		}
	}

	t.Run("X-Wing-Schlüssel: ablegen und holen, Konten getrennt", func(t *testing.T) {
		s := neu(t)
		xwingFehlt(t, s, "konto-a")
		muss(t, s.XwingSchluesselAblegen(ctx, "konto-a", []byte("xwing-a")))
		muss(t, s.XwingSchluesselAblegen(ctx, "konto-b", []byte("xwing-b")))
		xwingPruefen(t, s, "konto-a", "xwing-a")
		xwingPruefen(t, s, "konto-b", "xwing-b")
	})

	// KRITISCH: Der Platz ist nur einmal beschreibbar; ein zweites Ablegen
	// ändert nichts, auch mit denselben Bytes nicht.
	for _, fall := range []struct{ name, zweiter string }{
		{"anderen Schlüssel", "xwing-anders"},
		{"denselben Schlüssel", "xwing-a"},
	} {
		t.Run("X-Wing-Schlüssel: zweites Ablegen mit "+fall.name+" scheitert und behält den ersten", func(t *testing.T) {
			s := neu(t)
			muss(t, s.XwingSchluesselAblegen(ctx, "konto-a", []byte("xwing-a")))
			if err := s.XwingSchluesselAblegen(ctx, "konto-a", []byte(fall.zweiter)); !errors.Is(err, ErrVergeben) {
				t.Errorf("Fehler = %v, erwartet ErrVergeben", err)
			}
			xwingPruefen(t, s, "konto-a", "xwing-a")
		})
	}

	// KRITISCH: Legen mehrere Geräte gleichzeitig ab, gelingt es genau einem,
	// und alle holen danach dessen Schlüssel.
	t.Run("X-Wing-Schlüssel: gleichzeitig ablegen, genau einer gewinnt", func(t *testing.T) {
		s := neu(t)
		const geraete = 4
		var wg sync.WaitGroup
		fehler := make([]error, geraete)
		for i := range geraete {
			wg.Add(1)
			go func() {
				defer wg.Done()
				fehler[i] = s.XwingSchluesselAblegen(ctx, "konto-a", fmt.Appendf(nil, "geraet-%d", i))
			}()
		}
		wg.Wait()
		gewinner := -1
		for i, err := range fehler {
			switch {
			case err == nil && gewinner >= 0:
				t.Fatalf("Gerät %d und %d haben beide abgelegt", gewinner, i)
			case err == nil:
				gewinner = i
			case !errors.Is(err, ErrVergeben):
				t.Errorf("Gerät %d: Fehler = %v, erwartet ErrVergeben", i, err)
			}
		}
		if gewinner < 0 {
			t.Fatal("niemand hat abgelegt")
		}
		xwingPruefen(t, s, "konto-a", fmt.Sprintf("geraet-%d", gewinner))
	})

	// KRITISCH: BackupLoeschen (Neuanfang) nimmt den X-Wing-Schlüssel mit,
	// danach lässt sich ein neuer ablegen. Andere Konten bleiben.
	t.Run("X-Wing-Schlüssel: Backup löschen entfernt ihn, danach geht ein neuer", func(t *testing.T) {
		s := neu(t)
		muss(t, s.XwingSchluesselAblegen(ctx, "konto-a", []byte("xwing-a")))
		muss(t, s.XwingSchluesselAblegen(ctx, "konto-b", []byte("xwing-b")))
		muss(t, s.BackupLoeschen(ctx, "konto-a"))
		xwingFehlt(t, s, "konto-a")
		xwingPruefen(t, s, "konto-b", "xwing-b")
		muss(t, s.XwingSchluesselAblegen(ctx, "konto-a", []byte("xwing-neu")))
		xwingPruefen(t, s, "konto-a", "xwing-neu")
	})

	t.Run("X-Wing-Schlüssel: Konto entfernen löscht ihn, nur für dieses Konto", func(t *testing.T) {
		s := neu(t)
		a, err := s.Anmelden(ctx, "kennung-a", geraet("geraet-a", 0), sitzung("hash-a"))
		muss(t, err)
		b, err := s.Anmelden(ctx, "kennung-b", geraet("geraet-b", 0), sitzung("hash-b"))
		muss(t, err)
		muss(t, s.XwingSchluesselAblegen(ctx, a.KontoID, []byte("xwing-a")))
		muss(t, s.XwingSchluesselAblegen(ctx, b.KontoID, []byte("xwing-b")))
		_, err = s.LoeschungBeantragen(ctx, a.KontoID, t0)
		muss(t, err)
		muss(t, s.KontoEntfernen(ctx, a.KontoID, t0))
		xwingFehlt(t, s, a.KontoID)
		xwingPruefen(t, s, b.KontoID, "xwing-b")
	})
}
