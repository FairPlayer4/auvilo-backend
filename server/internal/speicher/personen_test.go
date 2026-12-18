package speicher

import (
	"errors"
	"testing"
)

// Die Entscheidung für GeraeteLogAnhaengen an der Grenze: Der Vertragstest
// prüft sie für beide Umsetzungen, aber nicht mit 1000 Einträgen.
func TestDarfLogAnhaengen(t *testing.T) {
	for _, fall := range []struct {
		name         string
		nummer       int64
		belegt       bool
		vorgaengerDa bool
		wantErr      error // nil: erlaubt
	}{
		{"erster Eintrag", 1, false, false, nil},
		{"nächster Eintrag", 7, false, true, nil},
		{"letzter erlaubter Eintrag", MaxGeraeteLog, false, true, nil},
		{"lehnt Eintrag über der Grenze ab", MaxGeraeteLog + 1, false, true, ErrLogVoll},
		{"lehnt belegte Nummer ab", 7, true, true, ErrLogNummer},
		{"lehnt Lücke ab", 7, false, false, ErrLogNummer},
		{"lehnt Nummer 0 ab", 0, false, true, ErrLogNummer},
	} {
		t.Run(fall.name, func(t *testing.T) {
			if err := darfLogAnhaengen(fall.nummer, fall.belegt, fall.vorgaengerDa); !errors.Is(err, fall.wantErr) {
				t.Errorf("Fehler = %v, erwartet %v", err, fall.wantErr)
			}
		})
	}
}
