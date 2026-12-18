package dienst

import (
	"context"
	"crypto/sha256"
	"errors"
	"log/slog"
	"slices"

	"connectrpc.com/connect"
	"google.golang.org/protobuf/proto"
	"google.golang.org/protobuf/types/known/timestamppb"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/speicher"
)

// Freigaben zwischen Personen, Schritt B3b (docs/b3-entwurf.md, E-B3-4 bis
// E-B3-6, freigaben.proto). Wie beim Bündel prüft der Server keine
// Signaturen. Er liest aus jedem Umschlag Freigabe, Version, Empfänger,
// Absender und Stufe, damit niemand einen Umschlag unter falschem Namen oder
// für eine andere Freigabe ablegt. Operationen sind für ihn nur Chiffrat.
//
// Alle Aufrufe brauchen ein freigeschaltetes Gerät (richtlinie.go).

// Grenzen (freigaben.proto, ID8; Mitglieder und Freigaben je Konto stehen im
// Speicher). Ein Umschlag mit X-Wing hat etwa 1,4 KiB. Eine Operation mit
// einer Checkliste hat wenige KiB.
const (
	MaxUmschlagInhalt         = 4 << 10  // 4 KiB
	MaxOperation              = 16 << 10 // 16 KiB
	OperationenJeAbruf        = 100
	NeueFreigabenJeTag        = 20
	OperationenJeTag          = 1000
	SchluesselVersionInB3     = 1
	textFreigabenLimit        = "Tageslimit für neue Freigaben erreicht – morgen wieder"
	textOperationenLimit      = "Tageslimit für Änderungen an Freigaben erreicht – morgen wieder"
	kontingentFreigaben       = "freigaben_anlegen"
	kontingentOperationen     = "freigaben_operationen"
	textFreigabeNichtGefunden = "Freigabe nicht gefunden"
)

type freigabenSpeicher interface {
	speicher.Freigaben
	BuendelHolen(ctx context.Context, kontoID string) (speicher.Buendel, error)
}

type freigabenDienst struct {
	speicher freigabenSpeicher
	limit    tageslimit
}

// istID: 128 Bit als 32 Zeichen 0-9a-f (wie die Konto-ID).
func istID(s string) bool { return speicher.IstKontoID(s) }

func errFreigabeNichtGefunden() error {
	return connect.NewError(connect.CodeNotFound, errors.New(textFreigabeNichtGefunden))
}

// freigabenFehler übersetzt die Fehler des Speichers.
func freigabenFehler(ctx context.Context, err error) error {
	switch {
	case errors.Is(err, speicher.ErrNichtGefunden):
		return errFreigabeNichtGefunden()
	case errors.Is(err, speicher.ErrVergeben):
		return connect.NewError(connect.CodeAlreadyExists, err)
	case errors.Is(err, speicher.ErrZuVieleMitglieder), errors.Is(err, speicher.ErrZuVieleFreigaben), errors.Is(err, speicher.ErrFreigabeVoll):
		slog.WarnContext(ctx, "Grenze einer Freigabe erreicht", "grund", err.Error())
		return connect.NewError(connect.CodeResourceExhausted, err)
	}
	return speicherFehler(ctx, err)
}

// neueOperation prüft eine Operation aus der Anfrage.
func neueOperation(op *v1.NeueOperation) (speicher.NeueOperation, error) {
	if !istID(op.GetOperationId()) {
		return speicher.NeueOperation{}, errUngueltig("operation_id im falschen Format")
	}
	if n := len(op.GetChiffrat()); n == 0 || n > MaxOperation {
		return speicher.NeueOperation{}, errUngueltig("chiffrat leer oder zu groß")
	}
	return speicher.NeueOperation{ID: op.GetOperationId(), Chiffrat: op.GetChiffrat()}, nil
}

// umschlagLesen prüft einen Umschlag und liest die Felder, nach denen der
// Speicher ihn ablegt.
//
// KRITISCH: Absender ist immer das eigene Konto (aus der Sitzung), und der
// Umschlag gehört zu genau dieser Freigabe. Sonst legte ein Mitglied einen
// Umschlag im Namen eines anderen ab, oder einen aus einer anderen Freigabe.
func umschlagLesen(u *v1.Umschlag, freigabeID, absender string) (speicher.Umschlag, error) {
	if err := pruefeSigniert(u.GetInhalt(), u.GetSignatur(), MaxUmschlagInhalt); err != nil {
		return speicher.Umschlag{}, err
	}
	var inhalt v1.UmschlagInhalt
	if err := proto.Unmarshal(u.GetInhalt(), &inhalt); err != nil {
		return speicher.Umschlag{}, errUngueltig("inhalt ist kein UmschlagInhalt")
	}
	switch {
	case inhalt.GetFreigabeId() != freigabeID:
		return speicher.Umschlag{}, errUngueltig("Umschlag gehört zu einer anderen Freigabe")
	case inhalt.GetAbsender() != absender:
		return speicher.Umschlag{}, errUngueltig("Umschlag von einem anderen Konto")
	case inhalt.GetSchluesselVersion() != SchluesselVersionInB3:
		return speicher.Umschlag{}, errUngueltig("Schlüsselversion muss 1 sein")
	case !speicher.IstKontoID(inhalt.GetEmpfaenger()):
		return speicher.Umschlag{}, errUngueltig("Empfänger im falschen Format")
	case len(inhalt.GetChiffrat()) == 0:
		return speicher.Umschlag{}, errUngueltig("Umschlag ohne Chiffrat")
	}
	switch inhalt.GetStufe() {
	case v1.Stufe_STUFE_KLASSISCH, v1.Stufe_STUFE_XWING:
	default:
		return speicher.Umschlag{}, errUngueltig("Stufe unbekannt")
	}
	return speicher.Umschlag{
		Version:    inhalt.GetSchluesselVersion(),
		Empfaenger: inhalt.GetEmpfaenger(),
		Absender:   inhalt.GetAbsender(),
		Stufe:      int32(inhalt.GetStufe()),
		Inhalt:     u.GetInhalt(),
		Signatur:   u.GetSignatur(),
	}, nil
}

// buendelPruefen: Jedes neue Mitglied braucht ein Bündel. Ohne Bündel hätte
// der Absender keinen Schlüssel zum Verpacken gehabt; die Konto-ID ist dann
// vertippt oder erfunden.
func (d *freigabenDienst) buendelPruefen(ctx context.Context, konten []string) error {
	for _, k := range konten {
		_, err := d.speicher.BuendelHolen(ctx, k)
		if errors.Is(err, speicher.ErrNichtGefunden) {
			return connect.NewError(connect.CodeFailedPrecondition, errors.New("ein Mitglied hat kein Bündel"))
		}
		if err != nil {
			return speicherFehler(ctx, err)
		}
	}
	return nil
}

// neueFreigabe prüft FreigabeAnlegen und baut daraus, was der Speicher
// ablegt. Das eigene Konto steht danach vorn (Absender der ersten Operation).
func neueFreigabe(msg *v1.FreigabeAnlegenRequest, eigenes string) (speicher.NeueFreigabe, error) {
	id := msg.GetFreigabeId()
	if !istID(id) {
		return speicher.NeueFreigabe{}, errUngueltig("freigabe_id im falschen Format")
	}
	mitglieder := msg.GetMitglieder()
	if len(mitglieder) > speicher.MaxMitglieder {
		return speicher.NeueFreigabe{}, connect.NewError(connect.CodeResourceExhausted, speicher.ErrZuVieleMitglieder)
	}
	// KRITISCH: Wer anlegt, ist Mitglied; sonst entstünde eine Freigabe, auf
	// die der Absender selbst keinen Zugriff hat, in fremdem Namen.
	if !slices.Contains(mitglieder, eigenes) {
		return speicher.NeueFreigabe{}, errUngueltig("das eigene Konto fehlt in den Mitgliedern")
	}
	geordnet := []string{eigenes}
	for _, m := range mitglieder {
		if !speicher.IstKontoID(m) {
			return speicher.NeueFreigabe{}, errUngueltig("Mitglied im falschen Format")
		}
		if m != eigenes {
			geordnet = append(geordnet, m)
		}
	}
	if len(geordnet) != len(mitglieder) || hatDoppelte(mitglieder) {
		return speicher.NeueFreigabe{}, errUngueltig("Mitglied doppelt")
	}
	// KRITISCH: Genau ein Umschlag je Mitglied, keiner für Fremde.
	if len(msg.GetUmschlaege()) != len(mitglieder) {
		return speicher.NeueFreigabe{}, errUngueltig("je Mitglied genau ein Umschlag")
	}
	var umschlaege []speicher.Umschlag
	empfaenger := map[string]bool{}
	for _, u := range msg.GetUmschlaege() {
		su, err := umschlagLesen(u, id, eigenes)
		if err != nil {
			return speicher.NeueFreigabe{}, err
		}
		if !slices.Contains(mitglieder, su.Empfaenger) || empfaenger[su.Empfaenger] {
			return speicher.NeueFreigabe{}, errUngueltig("je Mitglied genau ein Umschlag")
		}
		empfaenger[su.Empfaenger] = true
		umschlaege = append(umschlaege, su)
	}
	erste, err := neueOperation(msg.GetErsteOperation())
	if err != nil {
		return speicher.NeueFreigabe{}, err
	}
	// Prüfsumme über die ganze Anfrage: Eine Wiederholung mit denselben Bytes
	// ist gleich, alles andere nicht.
	roh, err := proto.MarshalOptions{Deterministic: true}.Marshal(msg)
	if err != nil {
		return speicher.NeueFreigabe{}, errUngueltig("Anfrage nicht serialisierbar")
	}
	summe := sha256.Sum256(roh)
	return speicher.NeueFreigabe{ID: id, Mitglieder: geordnet, Umschlaege: umschlaege, Erste: erste, Pruefsumme: summe[:]}, nil
}

func hatDoppelte(l []string) bool {
	gesehen := map[string]bool{}
	for _, s := range l {
		if gesehen[s] {
			return true
		}
		gesehen[s] = true
	}
	return false
}

func (d *freigabenDienst) FreigabeAnlegen(ctx context.Context, req *connect.Request[v1.FreigabeAnlegenRequest]) (*connect.Response[v1.FreigabeAnlegenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	n, err := neueFreigabe(req.Msg, id.KontoID)
	if err != nil {
		return nil, err
	}
	if err := d.buendelPruefen(ctx, n.Mitglieder); err != nil {
		return nil, err
	}
	if err := d.limit.verbrauche(ctx, kontingentFreigaben, id.KontoID, NeueFreigabenJeTag, textFreigabenLimit); err != nil {
		return nil, err
	}
	if err := d.speicher.FreigabeAnlegen(ctx, n, d.limit.jetzt()); err != nil {
		return nil, freigabenFehler(ctx, err)
	}
	slog.InfoContext(ctx, "Freigabe angelegt", "freigabe", n.ID, "mitglieder", len(n.Mitglieder))
	return connect.NewResponse(&v1.FreigabeAnlegenResponse{}), nil
}

func (d *freigabenDienst) FreigabenAuflisten(ctx context.Context, _ *connect.Request[v1.FreigabenAuflistenRequest]) (*connect.Response[v1.FreigabenAuflistenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	liste, err := d.speicher.FreigabenVon(ctx, id.KontoID)
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	antwort := &v1.FreigabenAuflistenResponse{}
	for _, f := range liste {
		antwort.Freigaben = append(antwort.Freigaben, &v1.FreigabeUebersicht{FreigabeId: f.ID, Mitglieder: f.Mitglieder, LetzteNummer: f.LetzteNummer})
	}
	return connect.NewResponse(antwort), nil
}

func (d *freigabenDienst) MitgliedHinzufuegen(ctx context.Context, req *connect.Request[v1.MitgliedHinzufuegenRequest]) (*connect.Response[v1.MitgliedHinzufuegenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	freigabeID, konto := req.Msg.GetFreigabeId(), req.Msg.GetKontoId()
	if !istID(freigabeID) {
		return nil, errFreigabeNichtGefunden()
	}
	if !speicher.IstKontoID(konto) {
		return nil, errUngueltig("konto_id im falschen Format")
	}
	u, err := umschlagLesen(req.Msg.GetUmschlag(), freigabeID, id.KontoID)
	if err != nil {
		return nil, err
	}
	// KRITISCH: Der Umschlag ist für das neue Mitglied, nicht für jemand
	// anderen in der Freigabe.
	if u.Empfaenger != konto {
		return nil, errUngueltig("Umschlag ist nicht für das neue Mitglied")
	}
	op, err := neueOperation(req.Msg.GetOperation())
	if err != nil {
		return nil, err
	}
	if err := d.buendelPruefen(ctx, []string{konto}); err != nil {
		return nil, err
	}
	if err := d.limit.verbrauche(ctx, kontingentOperationen, id.KontoID, OperationenJeTag, textOperationenLimit); err != nil {
		return nil, err
	}
	nr, err := d.speicher.MitgliedHinzufuegen(ctx, freigabeID, id.KontoID, konto, u, op, d.limit.jetzt())
	if err != nil {
		return nil, freigabenFehler(ctx, err)
	}
	slog.InfoContext(ctx, "Mitglied aufgenommen", "freigabe", freigabeID, "nummer", nr)
	return connect.NewResponse(&v1.MitgliedHinzufuegenResponse{Nummer: nr}), nil
}

func (d *freigabenDienst) UmschlagAblegen(ctx context.Context, req *connect.Request[v1.UmschlagAblegenRequest]) (*connect.Response[v1.UmschlagAblegenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	freigabeID := req.Msg.GetFreigabeId()
	if !istID(freigabeID) {
		return nil, errFreigabeNichtGefunden()
	}
	u, err := umschlagLesen(req.Msg.GetUmschlag(), freigabeID, id.KontoID)
	if err != nil {
		return nil, err
	}
	if err := d.speicher.UmschlagAblegen(ctx, freigabeID, u); err != nil {
		return nil, freigabenFehler(ctx, err)
	}
	slog.InfoContext(ctx, "Umschlag abgelegt", "freigabe", freigabeID, "stufe", v1.Stufe(u.Stufe).String())
	return connect.NewResponse(&v1.UmschlagAblegenResponse{}), nil
}

func (d *freigabenDienst) UmschlaegeHolen(ctx context.Context, req *connect.Request[v1.UmschlaegeHolenRequest]) (*connect.Response[v1.UmschlaegeHolenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	if !istID(req.Msg.GetFreigabeId()) {
		return nil, errFreigabeNichtGefunden()
	}
	liste, err := d.speicher.UmschlaegeFuer(ctx, req.Msg.GetFreigabeId(), id.KontoID)
	if err != nil {
		return nil, freigabenFehler(ctx, err)
	}
	antwort := &v1.UmschlaegeHolenResponse{}
	for _, u := range liste {
		antwort.Umschlaege = append(antwort.Umschlaege, &v1.Umschlag{Inhalt: u.Inhalt, Signatur: u.Signatur})
	}
	return connect.NewResponse(antwort), nil
}

func (d *freigabenDienst) OperationAnhaengen(ctx context.Context, req *connect.Request[v1.OperationAnhaengenRequest]) (*connect.Response[v1.OperationAnhaengenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	freigabeID := req.Msg.GetFreigabeId()
	if !istID(freigabeID) {
		return nil, errFreigabeNichtGefunden()
	}
	op, err := neueOperation(req.Msg.GetOperation())
	if err != nil {
		return nil, err
	}
	if err := d.limit.verbrauche(ctx, kontingentOperationen, id.KontoID, OperationenJeTag, textOperationenLimit); err != nil {
		return nil, err
	}
	nr, err := d.speicher.OperationAnhaengen(ctx, freigabeID, id.KontoID, op, d.limit.jetzt())
	if err != nil {
		return nil, freigabenFehler(ctx, err)
	}
	return connect.NewResponse(&v1.OperationAnhaengenResponse{Nummer: nr}), nil
}

func (d *freigabenDienst) OperationenHolen(ctx context.Context, req *connect.Request[v1.OperationenHolenRequest]) (*connect.Response[v1.OperationenHolenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	if !istID(req.Msg.GetFreigabeId()) {
		return nil, errFreigabeNichtGefunden()
	}
	if req.Msg.GetAb() < 1 {
		return nil, errUngueltig("ab muss mindestens 1 sein")
	}
	liste, err := d.speicher.OperationenHolen(ctx, req.Msg.GetFreigabeId(), id.KontoID, req.Msg.GetAb(), OperationenJeAbruf)
	if err != nil {
		return nil, freigabenFehler(ctx, err)
	}
	antwort := &v1.OperationenHolenResponse{}
	for _, o := range liste {
		antwort.Operationen = append(antwort.Operationen, &v1.GespeicherteOperation{
			Nummer: o.Nummer, OperationId: o.ID, Absender: o.Absender, Chiffrat: o.Chiffrat, Zeitpunkt: timestamppb.New(o.Zeitpunkt),
		})
	}
	return connect.NewResponse(antwort), nil
}
