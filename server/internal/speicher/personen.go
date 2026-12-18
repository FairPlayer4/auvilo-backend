package speicher

import (
	"context"
	"errors"
)

// Teilen zwischen Personen, Schritt B3a (docs/b3-entwurf.md): das öffentliche
// Bündel einer Person (E-B3-1) und das Geräte-Log (E-B3-2). Der Server prüft
// keine Signaturen; er hält nur Version und Nummer ein. Was in den Bytes
// steht, ist öffentlich (öffentliche Schlüssel, Geräte-IDs), aber nur die
// Clients können es prüfen.

// Fehler für Bündel und Geräte-Log.
var (
	// ErrBuendelVeraltet: Das Bündel hat keine höhere Version als das
	// gespeicherte.
	ErrBuendelVeraltet = errors.New("Bündel-Version ist nicht größer als die gespeicherte")
	// ErrLogNummer: Die Nummer des Eintrags ist nicht die nächste im Log.
	ErrLogNummer = errors.New("Nummer im Geräte-Log ist nicht die nächste")
	// ErrLogVoll: Das Log hat schon MaxGeraeteLog Einträge.
	ErrLogVoll = errors.New("Geräte-Log ist voll")
)

// MaxGeraeteLog ist die Zahl der Einträge, die das Geräte-Log eines Kontos
// höchstens hat. Ein Eintrag entsteht nur beim Freischalten und Sperren eines
// Geräts; 1000 erreicht kein Mensch. Die Grenze hält aber ein Gerät mit
// Fehler (oder einen Dieb mit freigeschaltetem Gerät) davon ab, den Speicher
// zu füllen.
const MaxGeraeteLog = 1000

// Buendel ist das signierte Bündel einer Person, wie es der Server ablegt.
type Buendel struct {
	Inhalt   []byte // serialisiertes BuendelInhalt (personen.proto)
	Signatur []byte
	Version  int64 // aus Inhalt gelesen; der Speicher vergleicht nur sie
}

// LogEintrag ist ein Eintrag im Geräte-Log.
type LogEintrag struct {
	Nummer   int64  // aus Inhalt gelesen, ab 1
	Inhalt   []byte // serialisiertes GeraeteLogInhalt (geraete.proto)
	Signatur []byte
}

// Personen ist der Teil von Speicher für Bündel und Geräte-Log. Beides
// löscht KontoEntfernen mit.
type Personen interface {
	// BuendelSpeichern ersetzt das Bündel des Kontos.
	//
	// KRITISCH: Nur mit höherer Version als der gespeicherten, geprüft in
	// derselben Transaktion; sonst ErrBuendelVeraltet, und nichts ändert sich.
	// So kann kein Gerät ein neueres Bündel durch ein älteres ersetzen.
	BuendelSpeichern(ctx context.Context, kontoID string, b Buendel) error

	// BuendelHolen liefert das Bündel des Kontos oder ErrNichtGefunden.
	BuendelHolen(ctx context.Context, kontoID string) (Buendel, error)

	// GeraeteLogAnhaengen hängt einen Eintrag an das Log des Kontos an.
	//
	// KRITISCH: Die Nummer muss genau die nächste sein (1 bei leerem Log),
	// geprüft in derselben Transaktion; sonst ErrLogNummer, und nichts ändert
	// sich. Zwei Geräte, die gleichzeitig dieselbe Nummer anhängen wollen,
	// schaffen es also nie beide. Über MaxGeraeteLog: ErrLogVoll.
	GeraeteLogAnhaengen(ctx context.Context, kontoID string, e LogEintrag) error

	// GeraeteLogHolen liefert höchstens max Einträge ab Nummer ab,
	// aufsteigend. Ein leeres Log ist kein Fehler.
	GeraeteLogHolen(ctx context.Context, kontoID string, ab int64, max int) ([]LogEintrag, error)

	// XwingSchluesselAblegen legt den privaten X-Wing-Schlüssel des Kontos ab,
	// mit dem Tresorschlüssel verschlüsselt (B3-9, Weg A in docs/b3-entwurf.md).
	//
	// KRITISCH: Nur einmal je Konto, geprüft beim Schreiben selbst (kein
	// Lesen davor); gibt es schon einen, ErrVergeben, und nichts ändert sich.
	// So überschreibt kein Gerät den Schlüssel, den die anderen schon nutzen,
	// auch nicht, wenn zwei gleichzeitig ablegen. Weg kommt er nur mit
	// BackupLoeschen und KontoEntfernen.
	XwingSchluesselAblegen(ctx context.Context, kontoID string, chiffrat []byte) error

	// XwingSchluesselHolen liefert das Chiffrat oder ErrNichtGefunden.
	XwingSchluesselHolen(ctx context.Context, kontoID string) ([]byte, error)
}

// darfBuendelSpeichern entscheidet BuendelSpeichern (aktuell = gespeicherte
// Version, 0 = keins).
func darfBuendelSpeichern(aktuell, neu int64) error {
	if neu <= aktuell {
		return ErrBuendelVeraltet
	}
	return nil
}

// darfLogAnhaengen entscheidet GeraeteLogAnhaengen: belegt = es gibt schon
// einen Eintrag mit dieser Nummer, vorgaengerDa = es gibt den Eintrag davor
// (bei Nummer 1 egal).
//
// KRITISCH: Keine Lücke, nichts doppelt, nicht über MaxGeraeteLog.
func darfLogAnhaengen(nummer int64, belegt, vorgaengerDa bool) error {
	switch {
	case nummer < 1 || belegt:
		return ErrLogNummer
	case nummer > MaxGeraeteLog:
		return ErrLogVoll
	case nummer > 1 && !vorgaengerDa:
		return ErrLogNummer
	}
	return nil
}
