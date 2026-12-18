package speicher

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"slices"
	"time"
)

// Freigaben zwischen Personen, Schritt B3b (docs/b3-entwurf.md, E-B3-4 bis
// E-B3-6). Der Server hält Mitglieder, Umschläge und das Log der Operationen.
// Er versteht keine Inhalte: Umschläge und Operationen sind für ihn Bytes.
// Maßgeblich für die Clients ist das signierte Log; die Mitgliederliste hier
// ist nur die Zugangssperre.

// Grenzen (freigaben.proto, ID8). Begründung in docs/b3-entwurf.md, „B3b im
// Einzelnen“.
const (
	MaxMitglieder       = 20
	MaxFreigabenJeKonto = 100
	MaxOperationen      = 10000
)

// Fehler für Freigaben. Eine Freigabe, in der das Konto nicht Mitglied ist,
// meldet ErrNichtGefunden wie eine, die es nicht gibt.
var (
	// ErrVergeben: ID oder Umschlag gibt es schon mit anderem Inhalt, oder das
	// Konto ist schon Mitglied.
	ErrVergeben = errors.New("schon vergeben")
	// ErrZuVieleMitglieder: Die Freigabe hätte mehr als MaxMitglieder.
	ErrZuVieleMitglieder = errors.New("zu viele Mitglieder")
	// ErrZuVieleFreigaben: Ein Konto wäre in mehr als MaxFreigabenJeKonto.
	ErrZuVieleFreigaben = errors.New("Konto ist in zu vielen Freigaben")
	// ErrFreigabeVoll: Das Log hat MaxOperationen Operationen.
	ErrFreigabeVoll = errors.New("Freigabe hat zu viele Operationen")
)

// Freigabe ist der Stand einer Freigabe, wie der Server ihn kennt.
type Freigabe struct {
	ID           string
	Mitglieder   []string // Konto-IDs, in der Reihenfolge des Beitritts
	LetzteNummer int64
}

// Umschlag ist ein signierter Umschlag mit den Feldern, nach denen der Server
// ihn ablegt (aus Inhalt gelesen).
type Umschlag struct {
	Version    int32
	Empfaenger string
	Absender   string
	Stufe      int32
	Inhalt     []byte // serialisiertes UmschlagInhalt (signiert.proto)
	Signatur   []byte
}

// NeueOperation ist eine Operation, wie sie der Client schickt.
type NeueOperation struct {
	ID       string
	Chiffrat []byte
}

// Operation ist eine Operation im Log.
type Operation struct {
	Nummer    int64
	ID        string
	Absender  string
	Chiffrat  []byte
	Zeitpunkt time.Time
}

// NeueFreigabe ist alles, was FreigabeAnlegen in einem Schritt ablegt.
type NeueFreigabe struct {
	ID         string
	Mitglieder []string
	Umschlaege []Umschlag
	Erste      NeueOperation
	// Pruefsumme über die ganze Anfrage. Wiederholt ein Client das Anlegen,
	// ist sie gleich; sonst war die ID schon vergeben.
	Pruefsumme []byte
}

// Freigaben ist der Teil von Speicher für Freigaben. KontoEntfernen nimmt
// das Konto aus allen Freigaben (E-B3-9).
//
// KRITISCH: Jede Methode mit einem Konto prüft in derselben Transaktion, dass
// es Mitglied ist (sonst ErrNichtGefunden). Ein entferntes Mitglied kommt so
// auch nicht mehr an Umschläge und Log.
type Freigaben interface {
	// FreigabeAnlegen legt Freigabe, Umschläge und die Operation mit Nummer 1
	// an. Absender der Operation ist das erste Mitglied.
	//
	// KRITISCH: Gibt es die ID schon, ändert sich nichts: gleiche Prüfsumme
	// = kein Fehler (Wiederholung), sonst ErrVergeben. Kein Mitglied darf
	// danach in mehr als MaxFreigabenJeKonto Freigaben sein
	// (ErrZuVieleFreigaben).
	FreigabeAnlegen(ctx context.Context, f NeueFreigabe, jetzt time.Time) error

	// FreigabenVon liefert die Freigaben, in denen das Konto Mitglied ist.
	FreigabenVon(ctx context.Context, kontoID string) ([]Freigabe, error)

	// MitgliedHinzufuegen nimmt kontoID auf, legt den Umschlag ab und hängt
	// die Operation von absender an. Liefert ihre Nummer.
	//
	// KRITISCH: absender muss Mitglied sein, kontoID noch nicht (sonst
	// ErrVergeben, außer bei einer Wiederholung: Gibt es die Operation schon
	// mit gleichem Absender und Chiffrat, kommt ihre Nummer zurück, und sonst
	// ändert sich nichts).
	MitgliedHinzufuegen(ctx context.Context, freigabeID, absender, kontoID string, u Umschlag, op NeueOperation, jetzt time.Time) (int64, error)

	// UmschlagAblegen legt einen Umschlag ab; Absender und Empfänger müssen
	// Mitglied sein. Es gibt höchstens einen je Version, Empfänger und Stufe:
	// derselbe noch einmal ist kein Fehler, ein anderer ErrVergeben.
	UmschlagAblegen(ctx context.Context, freigabeID string, u Umschlag) error

	// UmschlaegeFuer liefert die Umschläge der Freigabe für kontoID.
	UmschlaegeFuer(ctx context.Context, freigabeID, kontoID string) ([]Umschlag, error)

	// OperationAnhaengen hängt eine Operation an und liefert ihre Nummer.
	//
	// KRITISCH: Die Nummer vergibt der Speicher (letzte + 1) in derselben
	// Transaktion; zwei gleichzeitige Operationen bekommen nie dieselbe. Gibt
	// es die ID schon: gleicher Absender und gleiches Chiffrat = ihre Nummer,
	// sonst ErrVergeben.
	OperationAnhaengen(ctx context.Context, freigabeID, absender string, op NeueOperation, jetzt time.Time) (int64, error)

	// OperationenHolen liefert höchstens max Operationen ab Nummer ab,
	// aufsteigend.
	OperationenHolen(ctx context.Context, freigabeID, kontoID string, ab int64, max int) ([]Operation, error)
}

// pruefeMitglied: ErrNichtGefunden, wenn es die Freigabe nicht gibt oder
// kontoID nicht Mitglied ist.
func pruefeMitglied(f *Freigabe, kontoID string) error {
	if f == nil || !slices.Contains(f.Mitglieder, kontoID) {
		return ErrNichtGefunden
	}
	return nil
}

// darfAnhaengen entscheidet, ob absender eine neue Operation anhängen darf.
func darfAnhaengen(f *Freigabe, absender string) error {
	if err := pruefeMitglied(f, absender); err != nil {
		return err
	}
	if f.LetzteNummer >= MaxOperationen {
		return ErrFreigabeVoll
	}
	return nil
}

// wiederholung entscheidet, was mit einer Operation geschieht, deren ID es
// schon gibt: gleiche Operation = ihre Nummer, sonst ErrVergeben.
func wiederholung(alt Operation, absender string, op NeueOperation) (int64, error) {
	if alt.Absender != absender || !bytes.Equal(alt.Chiffrat, op.Chiffrat) {
		return 0, ErrVergeben
	}
	return alt.Nummer, nil
}

// darfAufnehmen entscheidet MitgliedHinzufuegen ohne Wiederholung;
// freigabenVonKonto ist die Zahl der Freigaben, in denen kontoID schon ist.
func darfAufnehmen(f *Freigabe, absender, kontoID string, freigabenVonKonto int) error {
	if err := darfAnhaengen(f, absender); err != nil {
		return err
	}
	switch {
	case slices.Contains(f.Mitglieder, kontoID):
		return ErrVergeben
	case len(f.Mitglieder) >= MaxMitglieder:
		return ErrZuVieleMitglieder
	case freigabenVonKonto >= MaxFreigabenJeKonto:
		return ErrZuVieleFreigaben
	}
	return nil
}

// darfAnlegen entscheidet FreigabeAnlegen. alt ist die Prüfsumme einer
// vorhandenen Freigabe mit dieser ID (nil = keine); freigaben ist je Mitglied
// die Zahl seiner Freigaben. schonDa = Wiederholung, nichts zu tun.
func darfAnlegen(alt []byte, f NeueFreigabe, freigaben []int) (schonDa bool, err error) {
	if alt != nil {
		if bytes.Equal(alt, f.Pruefsumme) {
			return true, nil
		}
		return false, ErrVergeben
	}
	if len(f.Mitglieder) > MaxMitglieder {
		return false, ErrZuVieleMitglieder
	}
	for _, n := range freigaben {
		if n >= MaxFreigabenJeKonto {
			return false, ErrZuVieleFreigaben
		}
	}
	return false, nil
}

// darfUmschlagAblegen entscheidet UmschlagAblegen. alt ist der vorhandene
// Umschlag an dieser Stelle (nil = keiner). schonDa = derselbe, nichts zu tun.
func darfUmschlagAblegen(f *Freigabe, u Umschlag, alt *Umschlag) (schonDa bool, err error) {
	if err := pruefeMitglied(f, u.Absender); err != nil {
		return false, err
	}
	if !slices.Contains(f.Mitglieder, u.Empfaenger) {
		// Für ein Nicht-Mitglied gäbe es keinen Leser; aufnehmen geht nur
		// über MitgliedHinzufuegen (mit Operation im Log).
		return false, ErrNichtGefunden
	}
	if alt != nil {
		if bytes.Equal(alt.Inhalt, u.Inhalt) && bytes.Equal(alt.Signatur, u.Signatur) {
			return true, nil
		}
		return false, ErrVergeben
	}
	return false, nil
}

// umschlagSchluessel ist die Stelle eines Umschlags: je Version, Empfänger
// und Stufe einer.
func umschlagSchluessel(u Umschlag) string {
	return fmt.Sprintf("%d_%s_%d", u.Version, u.Empfaenger, u.Stufe)
}
