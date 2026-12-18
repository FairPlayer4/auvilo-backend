package dienst

import (
	"context"
	"errors"
	"log/slog"

	"connectrpc.com/connect"
	"google.golang.org/protobuf/proto"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/geraeteschluessel"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/speicher"
)

// Teilen zwischen Personen, Schritt B3a (docs/b3-entwurf.md): das öffentliche
// Bündel einer Person (PersonenDienst, E-B3-1) und das Geräte-Log (im
// GeraeteDienst, E-B3-2). Beides darf nur ein freigeschaltetes Gerät
// (richtlinie.go).
//
// Der Server prüft keine Signaturen: Er hätte nichts davon, denn die Clients
// prüfen sie ohnehin, und ein manipulierter Server ließe die Prüfung weg. Er
// liest aus den signierten Bytes nur Konto-ID und Version bzw. Nummer, damit
// niemand ein Bündel oder einen Eintrag eines anderen Kontos ablegt und das
// Log lückenlos bleibt.

// Grenzen (personen.proto, geraete.proto). Ein Bündel enthält höchstens drei
// öffentliche Schlüssel; der größte ist X-Wing mit 1.216 Bytes (B3b). Ein
// Log-Eintrag hat nur IDs und einen Hash. Eine Tink-Signatur mit Ed25519 hat
// 69 Bytes; 256 lassen Luft für andere Verfahren.
const (
	MaxBuendelInhalt    = 4 << 10 // 4 KiB
	MaxLogInhalt        = 1 << 10 // 1 KiB
	MaxSignatur         = 256
	LogEintraegeJeAbruf = 100

	// BuendelJeTag begrenzt neue Bündel-Versionen je Konto und Tag. Eine neue
	// Version gibt es nur, wenn sich die Schlüssel ändern (Einrichten, X-Wing
	// dazu, Rotation); jede ist ein Schreibvorgang (ID8).
	BuendelJeTag      = 20
	textBuendelLimit  = "Tageslimit für neue Bündel-Versionen erreicht – morgen wieder"
	kontingentBuendel = "buendel_veroeffentlichen"
)

type personenSpeicher interface {
	BuendelSpeichern(ctx context.Context, kontoID string, b speicher.Buendel) error
	BuendelHolen(ctx context.Context, kontoID string) (speicher.Buendel, error)
}

type personenDienst struct {
	speicher personenSpeicher
	limit    tageslimit
}

func errUngueltig(grund string) error {
	return connect.NewError(connect.CodeInvalidArgument, errors.New(grund))
}

// pruefeSigniert prüft die Größen eines signierten Werts.
func pruefeSigniert(inhalt, signatur []byte, maxInhalt int) error {
	if len(inhalt) == 0 || len(inhalt) > maxInhalt {
		return errUngueltig("inhalt leer oder zu groß")
	}
	if len(signatur) == 0 || len(signatur) > MaxSignatur {
		return errUngueltig("signatur leer oder zu groß")
	}
	return nil
}

func (d *personenDienst) BuendelVeroeffentlichen(ctx context.Context, req *connect.Request[v1.BuendelVeroeffentlichenRequest]) (*connect.Response[v1.BuendelVeroeffentlichenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	b := req.Msg.GetBuendel()
	if err := pruefeSigniert(b.GetInhalt(), b.GetSignatur(), MaxBuendelInhalt); err != nil {
		return nil, err
	}
	var inhalt v1.BuendelInhalt
	if err := proto.Unmarshal(b.GetInhalt(), &inhalt); err != nil {
		return nil, errUngueltig("inhalt ist kein BuendelInhalt")
	}
	// KRITISCH: Ein Bündel nur für das eigene Konto (aus der Sitzung). Sonst
	// legte ein Konto unter seiner Konto-ID ein Bündel ab, das ein anderes
	// Konto nennt; die Clients lehnten es zwar ab, aber der Server soll so
	// etwas gar nicht erst speichern.
	if inhalt.GetKontoId() != id.KontoID {
		return nil, errUngueltig("Bündel gehört zu einem anderen Konto")
	}
	if inhalt.GetVersion() < 1 {
		return nil, errUngueltig("Version muss mindestens 1 sein")
	}
	// Erst nach den Prüfungen zählen, damit eine kaputte Anfrage kein
	// Kontingent verbraucht.
	if err := d.limit.verbrauche(ctx, kontingentBuendel, id.KontoID, BuendelJeTag, textBuendelLimit); err != nil {
		return nil, err
	}
	err = d.speicher.BuendelSpeichern(ctx, id.KontoID, speicher.Buendel{
		Inhalt:   b.GetInhalt(),
		Signatur: b.GetSignatur(),
		Version:  inhalt.GetVersion(),
	})
	if errors.Is(err, speicher.ErrBuendelVeraltet) {
		return nil, connect.NewError(connect.CodeFailedPrecondition, err)
	}
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	slog.InfoContext(ctx, "Bündel veröffentlicht", "version", inhalt.GetVersion(), "xwing", len(inhalt.GetVerpackenXwing()) > 0)
	return connect.NewResponse(&v1.BuendelVeroeffentlichenResponse{}), nil
}

func (d *personenDienst) BuendelHolen(ctx context.Context, req *connect.Request[v1.BuendelHolenRequest]) (*connect.Response[v1.BuendelHolenResponse], error) {
	if _, err := identitaet(ctx); err != nil {
		return nil, err
	}
	nichtDa := connect.NewError(connect.CodeNotFound, errors.New("kein Bündel für dieses Konto"))
	// Eine Konto-ID im falschen Format kann es nicht geben (wie unbekannt).
	if !speicher.IstKontoID(req.Msg.GetKontoId()) {
		return nil, nichtDa
	}
	b, err := d.speicher.BuendelHolen(ctx, req.Msg.GetKontoId())
	if errors.Is(err, speicher.ErrNichtGefunden) {
		return nil, nichtDa
	}
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	return connect.NewResponse(&v1.BuendelHolenResponse{
		Buendel: &v1.Buendel{Inhalt: b.Inhalt, Signatur: b.Signatur},
	}), nil
}

func (d *geraeteDienst) GeraeteLogAnhaengen(ctx context.Context, req *connect.Request[v1.GeraeteLogAnhaengenRequest]) (*connect.Response[v1.GeraeteLogAnhaengenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	e := req.Msg.GetEintrag()
	if err := pruefeSigniert(e.GetInhalt(), e.GetSignatur(), MaxLogInhalt); err != nil {
		return nil, err
	}
	var inhalt v1.GeraeteLogInhalt
	if err := proto.Unmarshal(e.GetInhalt(), &inhalt); err != nil {
		return nil, errUngueltig("inhalt ist kein GeraeteLogInhalt")
	}
	// KRITISCH: Nur in das Log des eigenen Kontos (wie beim Bündel).
	if inhalt.GetKontoId() != id.KontoID {
		return nil, errUngueltig("Eintrag gehört zu einem anderen Konto")
	}
	if !geraeteschluessel.IstGeraetID(inhalt.GetGeraetId()) {
		return nil, errUngueltig("Geräte-ID im falschen Format")
	}
	switch inhalt.GetArt() {
	case v1.GeraeteLogArt_GERAETE_LOG_ART_FREIGESCHALTET, v1.GeraeteLogArt_GERAETE_LOG_ART_GESPERRT:
	default:
		return nil, errUngueltig("Art unbekannt")
	}
	err = d.speicher.GeraeteLogAnhaengen(ctx, id.KontoID, speicher.LogEintrag{
		Nummer:   inhalt.GetNummer(),
		Inhalt:   e.GetInhalt(),
		Signatur: e.GetSignatur(),
	})
	switch {
	case errors.Is(err, speicher.ErrLogNummer):
		return nil, connect.NewError(connect.CodeFailedPrecondition, err)
	case errors.Is(err, speicher.ErrLogVoll):
		slog.WarnContext(ctx, "Geräte-Log voll", "nummer", inhalt.GetNummer())
		return nil, connect.NewError(connect.CodeResourceExhausted, err)
	case err != nil:
		return nil, speicherFehler(ctx, err)
	}
	slog.InfoContext(ctx, "Geräte-Log ergänzt", "nummer", inhalt.GetNummer(), "geraet", inhalt.GetGeraetId(), "art", inhalt.GetArt().String())
	return connect.NewResponse(&v1.GeraeteLogAnhaengenResponse{}), nil
}

func (d *geraeteDienst) GeraeteLogHolen(ctx context.Context, req *connect.Request[v1.GeraeteLogHolenRequest]) (*connect.Response[v1.GeraeteLogHolenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	if req.Msg.GetAb() < 1 {
		return nil, errUngueltig("ab muss mindestens 1 sein")
	}
	liste, err := d.speicher.GeraeteLogHolen(ctx, id.KontoID, req.Msg.GetAb(), LogEintraegeJeAbruf)
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	antwort := &v1.GeraeteLogHolenResponse{}
	for _, e := range liste {
		antwort.Eintraege = append(antwort.Eintraege, &v1.GeraeteLogEintrag{Inhalt: e.Inhalt, Signatur: e.Signatur})
	}
	return connect.NewResponse(antwort), nil
}
