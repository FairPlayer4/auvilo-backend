package speicher

import (
	"context"
	"slices"
)

// Bündel und Geräte-Log im Arbeitsspeicher (siehe personen.go).

func (a *Arbeitsspeicher) BuendelSpeichern(_ context.Context, kontoID string, b Buendel) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	if err := darfBuendelSpeichern(a.buendel[kontoID].Version, b.Version); err != nil {
		return err
	}
	a.buendel[kontoID] = Buendel{Inhalt: slices.Clone(b.Inhalt), Signatur: slices.Clone(b.Signatur), Version: b.Version}
	return nil
}

func (a *Arbeitsspeicher) BuendelHolen(_ context.Context, kontoID string) (Buendel, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	b, ok := a.buendel[kontoID]
	if !ok {
		return Buendel{}, ErrNichtGefunden
	}
	return Buendel{Inhalt: slices.Clone(b.Inhalt), Signatur: slices.Clone(b.Signatur), Version: b.Version}, nil
}

func (a *Arbeitsspeicher) GeraeteLogAnhaengen(_ context.Context, kontoID string, e LogEintrag) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	// Das Log ist lückenlos: Eintrag n liegt an Stelle n-1.
	log := a.geraeteLog[kontoID]
	anzahl := int64(len(log))
	if err := darfLogAnhaengen(e.Nummer, e.Nummer >= 1 && e.Nummer <= anzahl, e.Nummer-1 <= anzahl); err != nil {
		return err
	}
	a.geraeteLog[kontoID] = append(log, LogEintrag{Nummer: e.Nummer, Inhalt: slices.Clone(e.Inhalt), Signatur: slices.Clone(e.Signatur)})
	return nil
}

func (a *Arbeitsspeicher) GeraeteLogHolen(_ context.Context, kontoID string, ab int64, max int) ([]LogEintrag, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	var liste []LogEintrag
	for _, e := range a.geraeteLog[kontoID] {
		if e.Nummer >= ab && len(liste) < max {
			liste = append(liste, LogEintrag{Nummer: e.Nummer, Inhalt: slices.Clone(e.Inhalt), Signatur: slices.Clone(e.Signatur)})
		}
	}
	return liste, nil
}

func (a *Arbeitsspeicher) XwingSchluesselAblegen(_ context.Context, kontoID string, chiffrat []byte) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	if _, da := a.xwing[kontoID]; da {
		return ErrVergeben
	}
	a.xwing[kontoID] = slices.Clone(chiffrat)
	return nil
}

func (a *Arbeitsspeicher) XwingSchluesselHolen(_ context.Context, kontoID string) ([]byte, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	c, da := a.xwing[kontoID]
	if !da {
		return nil, ErrNichtGefunden
	}
	return slices.Clone(c), nil
}
