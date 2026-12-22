package dienst

import (
	"bytes"
	"context"
	"fmt"
	"net/http"
	"slices"
	"strings"
	"testing"

	"connectrpc.com/connect"
	"google.golang.org/protobuf/proto"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
	"github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1/avlreminderv1connect"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/testhilfe"
)

// Freigaben (teilen.go). Signaturen, Umschläge und Operationen sind hier
// Platzhalter: Der Server prüft und entschlüsselt sie nicht (das tun die
// Clients, client/protokoll); er liest nur die IDs im Umschlag.

func (ts *testServer) freigaben() avlreminderv1connect.FreigabeDienstClient {
	return avlreminderv1connect.NewFreigabeDienstClient(http.DefaultClient, ts.url)
}

// id: eine gültige Freigabe- oder Operation-ID aus einer Zahl.
func id(n int) string { return fmt.Sprintf("%032x", n) }

var freigabe1 = id(1)

// Die Grenzen aus freigaben.proto als eigene Zahlen, nicht als Konstanten des
// Dienstes: Sonst bliebe der Test grün, wenn jemand sie ändert.
const (
	umschlagGrenze        = 4 << 10
	operationGrenze       = 16 << 10
	mitgliederGrenze      = 20
	operationenProAbruf   = 100
	neueFreigabenProTag   = 20
	neueOperationenProTag = 1000
)

// umschlagDaten beschreibt einen Umschlag; umschlag() baut ihn.
type umschlagDaten struct {
	freigabe, empfaenger, absender string
	version                        int32
	stufe                          v1.Stufe
	chiffrat                       string
}

func umschlag(t *testing.T, d umschlagDaten) *v1.Umschlag {
	t.Helper()
	if d.chiffrat == "" {
		d.chiffrat = "chiffrat"
	}
	inhalt, err := proto.Marshal(&v1.UmschlagInhalt{
		FreigabeId: d.freigabe, SchluesselVersion: d.version, Empfaenger: d.empfaenger,
		Absender: d.absender, Stufe: d.stufe, Chiffrat: []byte(d.chiffrat),
	})
	if err != nil {
		t.Fatal(err)
	}
	return &v1.Umschlag{Inhalt: inhalt, Signatur: []byte("signatur")}
}

// umschlagVon: Umschlag Stufe X-Wing, Version 1, für freigabe1.
func umschlagVon(t *testing.T, absender, empfaenger string) *v1.Umschlag {
	t.Helper()
	return umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: empfaenger, absender: absender, version: 1, stufe: v1.Stufe_STUFE_XWING})
}

func operation(n int) *v1.NeueOperation {
	return &v1.NeueOperation{OperationId: id(1000 + n), Chiffrat: fmt.Appendf(nil, "operation-%d", n)}
}

// anlegenAnfrage: absender legt freigabe1 mit den Mitgliedern an.
func anlegenAnfrage(t *testing.T, absender string, mitglieder ...string) *v1.FreigabeAnlegenRequest {
	t.Helper()
	req := &v1.FreigabeAnlegenRequest{FreigabeId: freigabe1, Mitglieder: mitglieder, ErsteOperation: operation(1)}
	for _, m := range mitglieder {
		req.Umschlaege = append(req.Umschlaege, umschlagVon(t, absender, m))
	}
	return req
}

func (ts *testServer) freigabeAnlegen(token string, req *v1.FreigabeAnlegenRequest) error {
	_, err := ts.freigaben().FreigabeAnlegen(context.Background(), mitSitzung(req, token))
	return err
}

func (ts *testServer) freigabenAuflisten(t *testing.T, token string) []*v1.FreigabeUebersicht {
	t.Helper()
	res, err := ts.freigaben().FreigabenAuflisten(context.Background(), mitSitzung(&v1.FreigabenAuflistenRequest{}, token))
	if err != nil {
		t.Fatal(err)
	}
	return res.Msg.GetFreigaben()
}

func (ts *testServer) umschlaegeHolen(token, freigabeID string) ([]*v1.Umschlag, error) {
	res, err := ts.freigaben().UmschlaegeHolen(context.Background(), mitSitzung(&v1.UmschlaegeHolenRequest{FreigabeId: freigabeID}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg.GetUmschlaege(), nil
}

func (ts *testServer) operationAnhaengen(token, freigabeID string, op *v1.NeueOperation) (int64, error) {
	res, err := ts.freigaben().OperationAnhaengen(context.Background(), mitSitzung(&v1.OperationAnhaengenRequest{FreigabeId: freigabeID, Operation: op}, token))
	if err != nil {
		return 0, err
	}
	return res.Msg.GetNummer(), nil
}

func (ts *testServer) operationenHolen(token, freigabeID string, ab int64) ([]*v1.GespeicherteOperation, error) {
	res, err := ts.freigaben().OperationenHolen(context.Background(), mitSitzung(&v1.OperationenHolenRequest{FreigabeId: freigabeID, Ab: ab}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg.GetOperationen(), nil
}

func (ts *testServer) mitgliedHinzufuegen(token, freigabeID, konto string, u *v1.Umschlag, op *v1.NeueOperation) (int64, error) {
	res, err := ts.freigaben().MitgliedHinzufuegen(context.Background(), mitSitzung(&v1.MitgliedHinzufuegenRequest{
		FreigabeId: freigabeID, KontoId: konto, Umschlag: u, Operation: op,
	}, token))
	if err != nil {
		return 0, err
	}
	return res.Msg.GetNummer(), nil
}

func (ts *testServer) umschlagAblegen(token, freigabeID string, u *v1.Umschlag) error {
	_, err := ts.freigaben().UmschlagAblegen(context.Background(), mitSitzung(&v1.UmschlagAblegenRequest{FreigabeId: freigabeID, Umschlag: u}, token))
	return err
}

// person meldet ein weiteres Konto an.
func (ts *testServer) person(t *testing.T, sub string) personAngemeldet {
	t.Helper()
	p := personAngemeldet{geraet: testhilfe.NeuesGeraet(t)}
	a := ts.anmelden(t, sub, p.geraet)
	p.sitzung, p.kontoID = a.Sitzung.Token, a.KontoId
	return p
}

// mitBuendel veröffentlicht für jede Person ein Bündel.
func (ts *testServer) mitBuendel(t *testing.T, personen ...personAngemeldet) {
	t.Helper()
	for _, p := range personen {
		if err := ts.buendelVeroeffentlichen(p.sitzung, buendelBytes(t, p.kontoID, 1), []byte("signatur")); err != nil {
			t.Fatal(err)
		}
	}
}

// teilen: Kevin und Anna mit Bündel, Kevin legt freigabe1 mit beiden an.
func (ts *testServer) teilen(t *testing.T) (kevin, anna personAngemeldet) {
	t.Helper()
	kevin, anna = ts.zweiPersonen(t)
	ts.mitBuendel(t, kevin, anna)
	if err := ts.freigabeAnlegen(kevin.sitzung, anlegenAnfrage(t, kevin.kontoID, kevin.kontoID, anna.kontoID)); err != nil {
		t.Fatal(err)
	}
	return kevin, anna
}

// opIDs liefert die Operation-IDs des Logs ab 1.
func (ts *testServer) opIDs(t *testing.T, token string) []string {
	t.Helper()
	ops, err := ts.operationenHolen(token, freigabe1, 1)
	if err != nil {
		t.Fatal(err)
	}
	var ids []string
	for _, o := range ops {
		ids = append(ids, o.GetOperationId())
	}
	return ids
}

// Ablauf aus E-B3-4: Kevin legt eine Freigabe mit Anna an. Beide sehen sie,
// Anna bekommt ihren Umschlag und schreibt ins Log, Kevin liest mit.
func TestFreigabeAnlegenUndGemeinsamNutzen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.zweiPersonen(t)
	ts.mitBuendel(t, kevin, anna)
	// Reihenfolge in der Anfrage egal: Wer anlegt, steht vorn.
	req := anlegenAnfrage(t, kevin.kontoID, anna.kontoID, kevin.kontoID)
	if err := ts.freigabeAnlegen(kevin.sitzung, req); err != nil {
		t.Fatal(err)
	}
	for _, p := range []personAngemeldet{kevin, anna} {
		liste := ts.freigabenAuflisten(t, p.sitzung)
		if len(liste) != 1 || liste[0].GetFreigabeId() != freigabe1 || liste[0].GetLetzteNummer() != 1 ||
			!slices.Equal(liste[0].GetMitglieder(), []string{kevin.kontoID, anna.kontoID}) {
			t.Errorf("Freigaben = %v", liste)
		}
	}
	umschlaege, err := ts.umschlaegeHolen(anna.sitzung, freigabe1)
	if err != nil {
		t.Fatal(err)
	}
	if len(umschlaege) != 1 || !bytes.Equal(umschlaege[0].GetInhalt(), req.GetUmschlaege()[0].GetInhalt()) {
		t.Errorf("Annas Umschläge = %v, erwartet genau ihren", umschlaege)
	}
	nr, err := ts.operationAnhaengen(anna.sitzung, freigabe1, operation(2))
	if err != nil || nr != 2 {
		t.Fatalf("Anhängen = %d, %v; erwartet 2", nr, err)
	}
	ops, err := ts.operationenHolen(kevin.sitzung, freigabe1, 1)
	if err != nil {
		t.Fatal(err)
	}
	if len(ops) != 2 || ops[0].GetAbsender() != kevin.kontoID || ops[1].GetAbsender() != anna.kontoID ||
		!bytes.Equal(ops[1].GetChiffrat(), operation(2).GetChiffrat()) || !ops[1].GetZeitpunkt().AsTime().Equal(start) {
		t.Errorf("Log = %v", ops)
	}
}

func TestFreigabeAnlegenWiederholen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.teilen(t)
	erwarteCodeOderOK(t, ts.freigabeAnlegen(kevin.sitzung, anlegenAnfrage(t, kevin.kontoID, kevin.kontoID, anna.kontoID)), 0)
	// KRITISCH: Dieselbe ID mit anderem Inhalt überschreibt nichts.
	erwarteCode(t, ts.freigabeAnlegen(kevin.sitzung, anlegenAnfrage(t, kevin.kontoID, kevin.kontoID)), connect.CodeAlreadyExists)
	erwarteCode(t, ts.freigabeAnlegen(anna.sitzung, anlegenAnfrage(t, anna.kontoID, anna.kontoID)), connect.CodeAlreadyExists)
	if ids := ts.opIDs(t, anna.sitzung); !slices.Equal(ids, []string{operation(1).GetOperationId()}) {
		t.Errorf("Log = %v", ids)
	}
}

// KRITISCH: Jede fehlerhafte Anfrage legt nichts an.
func TestFreigabeAnlegenLehntAb(t *testing.T) {
	for _, fall := range []struct {
		name string
		// aendern bekommt eine gültige Anfrage von Kevin für Kevin und Anna;
		// ben ist ein drittes Konto mit Bündel, ohne ist eins ohne.
		aendern func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, ben, ohne string)
		code    connect.Code
	}{
		{"Freigabe-ID im falschen Format", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.FreigabeId = "F1"
		}, connect.CodeInvalidArgument},
		{"ohne das eigene Konto", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, ben, _ string) {
			r.Mitglieder = []string{anna, ben}
			r.Umschlaege = []*v1.Umschlag{umschlagVon(t, kevin, anna), umschlagVon(t, kevin, ben)}
		}, connect.CodeInvalidArgument},
		{"Mitglied doppelt", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, _, _ string) {
			r.Mitglieder = append(r.Mitglieder, anna)
			r.Umschlaege = append(r.Umschlaege, umschlagVon(t, kevin, anna))
		}, connect.CodeInvalidArgument},
		{"Mitglied im falschen Format", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, _, _, _ string) {
			r.Mitglieder = append(r.Mitglieder, "FREMD")
			r.Umschlaege = append(r.Umschlaege, umschlagVon(t, kevin, "FREMD"))
		}, connect.CodeInvalidArgument},
		{"Umschlag fehlt", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.Umschlaege = r.Umschlaege[:1]
		}, connect.CodeInvalidArgument},
		{"zwei Umschläge für ein Mitglied, keiner für das andere", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, _, _ string) {
			r.Umschlaege[0] = umschlagVon(t, kevin, anna)
		}, connect.CodeInvalidArgument},
		{"Umschlag für ein Nicht-Mitglied", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, _, ben, _ string) {
			r.Umschlaege[1] = umschlagVon(t, kevin, ben)
		}, connect.CodeInvalidArgument},
		{"Umschlag einer anderen Freigabe", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, _, _ string) {
			r.Umschlaege[1] = umschlag(t, umschlagDaten{freigabe: id(2), empfaenger: anna, absender: kevin, version: 1, stufe: v1.Stufe_STUFE_XWING})
		}, connect.CodeInvalidArgument},
		{"Umschlag im Namen eines anderen", func(t *testing.T, r *v1.FreigabeAnlegenRequest, _, anna, _, _ string) {
			r.Umschlaege[1] = umschlagVon(t, anna, anna)
		}, connect.CodeInvalidArgument},
		{"Umschlag mit Schlüsselversion 2", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, _, _ string) {
			r.Umschlaege[1] = umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: anna, absender: kevin, version: 2, stufe: v1.Stufe_STUFE_XWING})
		}, connect.CodeInvalidArgument},
		{"Umschlag ohne Stufe", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, _, _ string) {
			r.Umschlaege[1] = umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: anna, absender: kevin, version: 1})
		}, connect.CodeInvalidArgument},
		{"Umschlag zu groß", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, anna, _, _ string) {
			r.Umschlaege[1] = umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: anna, absender: kevin, version: 1, stufe: v1.Stufe_STUFE_XWING,
				chiffrat: string(make([]byte, umschlagGrenze))})
		}, connect.CodeInvalidArgument},
		{"Umschlag ohne Signatur", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.Umschlaege[1].Signatur = nil
		}, connect.CodeInvalidArgument},
		{"Umschlag ohne lesbaren Inhalt", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.Umschlaege[1].Inhalt = []byte{0xff, 0xff}
		}, connect.CodeInvalidArgument},
		{"Operation-ID im falschen Format", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.ErsteOperation.OperationId = "op1"
		}, connect.CodeInvalidArgument},
		{"Operation leer", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.ErsteOperation.Chiffrat = nil
		}, connect.CodeInvalidArgument},
		{"Operation zu groß", func(_ *testing.T, r *v1.FreigabeAnlegenRequest, _, _, _, _ string) {
			r.ErsteOperation.Chiffrat = make([]byte, operationGrenze+1)
		}, connect.CodeInvalidArgument},
		{"Mitglied ohne Bündel", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, _, _, ohne string) {
			r.Mitglieder = append(r.Mitglieder, ohne)
			r.Umschlaege = append(r.Umschlaege, umschlagVon(t, kevin, ohne))
		}, connect.CodeFailedPrecondition},
		{"mehr Mitglieder als erlaubt", func(t *testing.T, r *v1.FreigabeAnlegenRequest, kevin, _, _, _ string) {
			for i := len(r.Mitglieder); i <= mitgliederGrenze; i++ {
				r.Mitglieder = append(r.Mitglieder, id(500+i))
				r.Umschlaege = append(r.Umschlaege, umschlagVon(t, kevin, id(500+i)))
			}
		}, connect.CodeResourceExhausted},
	} {
		t.Run("lehnt "+fall.name+" ab", func(t *testing.T) {
			ts := neuerTestServer(t)
			kevin, anna := ts.zweiPersonen(t)
			ben := ts.person(t, "google-ben")
			ohne := ts.person(t, "google-ohne")
			ts.mitBuendel(t, kevin, anna, ben)
			req := anlegenAnfrage(t, kevin.kontoID, kevin.kontoID, anna.kontoID)
			fall.aendern(t, req, kevin.kontoID, anna.kontoID, ben.kontoID, ohne.kontoID)
			erwarteCode(t, ts.freigabeAnlegen(kevin.sitzung, req), fall.code)
			for _, p := range []personAngemeldet{kevin, anna, ben, ohne} {
				if liste := ts.freigabenAuflisten(t, p.sitzung); len(liste) != 0 {
					t.Errorf("Freigaben = %v, erwartet keine", liste)
				}
			}
		})
	}
}

// KRITISCH: Wer nicht Mitglied ist, kommt an nichts heran und erfährt nicht,
// ob es die Freigabe gibt (not_found wie für eine unbekannte).
func TestFreigabeNurFuerMitglieder(t *testing.T) {
	for _, freigabeID := range []string{freigabe1, id(99), "kaputt"} {
		for _, fall := range []struct {
			name string
			tu   func(t *testing.T, ts *testServer, ben, anna personAngemeldet) error
		}{
			{"Umschläge holen", func(_ *testing.T, ts *testServer, ben, _ personAngemeldet) error {
				_, err := ts.umschlaegeHolen(ben.sitzung, freigabeID)
				return err
			}},
			{"Operationen holen", func(_ *testing.T, ts *testServer, ben, _ personAngemeldet) error {
				_, err := ts.operationenHolen(ben.sitzung, freigabeID, 1)
				return err
			}},
			{"Operation anhängen", func(_ *testing.T, ts *testServer, ben, _ personAngemeldet) error {
				_, err := ts.operationAnhaengen(ben.sitzung, freigabeID, operation(2))
				return err
			}},
			{"sich selbst aufnehmen", func(t *testing.T, ts *testServer, ben, _ personAngemeldet) error {
				u := umschlag(t, umschlagDaten{freigabe: freigabeID, empfaenger: ben.kontoID, absender: ben.kontoID, version: 1, stufe: v1.Stufe_STUFE_XWING})
				_, err := ts.mitgliedHinzufuegen(ben.sitzung, freigabeID, ben.kontoID, u, operation(2))
				return err
			}},
			{"Umschlag ablegen", func(t *testing.T, ts *testServer, ben, anna personAngemeldet) error {
				u := umschlag(t, umschlagDaten{freigabe: freigabeID, empfaenger: anna.kontoID, absender: ben.kontoID, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH})
				return ts.umschlagAblegen(ben.sitzung, freigabeID, u)
			}},
		} {
			t.Run(fmt.Sprintf("lehnt %s für Freigabe %s ab", fall.name, freigabeID), func(t *testing.T) {
				ts := neuerTestServer(t)
				kevin, anna := ts.teilen(t)
				ben := ts.person(t, "google-ben")
				ts.mitBuendel(t, ben)
				erwarteCode(t, fall.tu(t, ts, ben, anna), connect.CodeNotFound)
				if ids := ts.opIDs(t, kevin.sitzung); len(ids) != 1 {
					t.Errorf("Log = %v, erwartet nur die erste Operation", ids)
				}
				if u, _ := ts.umschlaegeHolen(anna.sitzung, freigabe1); len(u) != 1 {
					t.Errorf("Annas Umschläge = %d, erwartet 1", len(u))
				}
				if liste := ts.freigabenAuflisten(t, ben.sitzung); len(liste) != 0 {
					t.Errorf("Ben ist in %v", liste)
				}
			})
		}
	}
}

func TestMitgliedHinzufuegen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.teilen(t)
	ben := ts.person(t, "google-ben")
	ts.mitBuendel(t, ben)
	nr, err := ts.mitgliedHinzufuegen(anna.sitzung, freigabe1, ben.kontoID, umschlagVon(t, anna.kontoID, ben.kontoID), operation(2))
	if err != nil || nr != 2 {
		t.Fatalf("Aufnehmen = %d, %v; erwartet 2", nr, err)
	}
	liste := ts.freigabenAuflisten(t, ben.sitzung)
	if len(liste) != 1 || !slices.Equal(liste[0].GetMitglieder(), []string{kevin.kontoID, anna.kontoID, ben.kontoID}) {
		t.Errorf("Bens Freigaben = %v", liste)
	}
	if u, err := ts.umschlaegeHolen(ben.sitzung, freigabe1); err != nil || len(u) != 1 {
		t.Errorf("Bens Umschläge = %v, %v", u, err)
	}
	// Wiederholung: dieselbe Nummer, nichts doppelt.
	nr, err = ts.mitgliedHinzufuegen(anna.sitzung, freigabe1, ben.kontoID, umschlagVon(t, anna.kontoID, ben.kontoID), operation(2))
	if err != nil || nr != 2 {
		t.Errorf("Wiederholung = %d, %v; erwartet 2", nr, err)
	}
	if ids := ts.opIDs(t, ben.sitzung); len(ids) != 2 {
		t.Errorf("Log = %v", ids)
	}
}

// KRITISCH: Aufnehmen nur mit passendem Umschlag und nur Konten mit Bündel.
func TestMitgliedHinzufuegenLehntAb(t *testing.T) {
	for _, fall := range []struct {
		name  string
		konto func(anna, ben, ohne personAngemeldet) string
		// Umschlag von Kevin; empfaenger nil = für das neue Konto.
		empfaenger func(anna, ben personAngemeldet) string
		code       connect.Code
	}{
		{"Umschlag für ein anderes Mitglied", func(_, ben, _ personAngemeldet) string { return ben.kontoID },
			func(anna, _ personAngemeldet) string { return anna.kontoID }, connect.CodeInvalidArgument},
		{"Konto-ID im falschen Format", func(_, _, _ personAngemeldet) string { return "BEN" },
			func(_, _ personAngemeldet) string { return "BEN" }, connect.CodeInvalidArgument},
		{"Konto ohne Bündel", func(_, _, ohne personAngemeldet) string { return ohne.kontoID }, nil, connect.CodeFailedPrecondition},
		{"Konto, das schon Mitglied ist", func(anna, _, _ personAngemeldet) string { return anna.kontoID }, nil, connect.CodeAlreadyExists},
	} {
		t.Run("lehnt "+fall.name+" ab", func(t *testing.T) {
			ts := neuerTestServer(t)
			kevin, anna := ts.teilen(t)
			ben := ts.person(t, "google-ben")
			ohne := ts.person(t, "google-ohne")
			ts.mitBuendel(t, ben)
			konto := fall.konto(anna, ben, ohne)
			empfaenger := konto
			if fall.empfaenger != nil {
				empfaenger = fall.empfaenger(anna, ben)
			}
			_, err := ts.mitgliedHinzufuegen(kevin.sitzung, freigabe1, konto, umschlagVon(t, kevin.kontoID, empfaenger), operation(2))
			erwarteCode(t, err, fall.code)
			if liste := ts.freigabenAuflisten(t, kevin.sitzung); len(liste[0].GetMitglieder()) != 2 {
				t.Errorf("Mitglieder = %v", liste[0].GetMitglieder())
			}
			if ids := ts.opIDs(t, kevin.sitzung); len(ids) != 1 {
				t.Errorf("Log = %v", ids)
			}
		})
	}
}

// Nach einer Herabstufung (E-B3-5) legt ein Mitglied einen klassischen
// Umschlag für ein anderes ab.
func TestUmschlagAblegen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.teilen(t)
	klassisch := umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: kevin.kontoID, absender: anna.kontoID, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH})
	erwarteCodeOderOK(t, ts.umschlagAblegen(anna.sitzung, freigabe1, klassisch), 0)
	erwarteCodeOderOK(t, ts.umschlagAblegen(anna.sitzung, freigabe1, klassisch), 0)
	if u, err := ts.umschlaegeHolen(kevin.sitzung, freigabe1); err != nil || len(u) != 2 {
		t.Errorf("Kevins Umschläge = %v, %v; erwartet 2", u, err)
	}
}

// Der größte erlaubte Umschlag geht; über der Grenze: TestFreigabeAnlegenLehntAb.
func TestUmschlagBisZurGrenze(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.teilen(t)
	d := umschlagDaten{freigabe: freigabe1, empfaenger: anna.kontoID, absender: kevin.kontoID, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH, chiffrat: strings.Repeat("c", umschlagGrenze/2)}
	d.chiffrat += strings.Repeat("c", umschlagGrenze-len(umschlag(t, d).GetInhalt()))
	u := umschlag(t, d)
	if len(u.GetInhalt()) != umschlagGrenze {
		t.Fatalf("Inhalt hat %d Bytes, erwartet %d", len(u.GetInhalt()), umschlagGrenze)
	}
	if err := ts.umschlagAblegen(kevin.sitzung, freigabe1, u); err != nil {
		t.Error(err)
	}
}

// KRITISCH: Ein Umschlag wird nie ersetzt und nie in fremdem Namen abgelegt.
func TestUmschlagAblegenLehntAb(t *testing.T) {
	for _, fall := range []struct {
		name string
		u    func(t *testing.T, kevin, anna string) *v1.Umschlag
		code connect.Code
	}{
		{"anderen Inhalt an derselben Stelle", func(t *testing.T, kevin, anna string) *v1.Umschlag {
			return umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: kevin, absender: anna, version: 1, stufe: v1.Stufe_STUFE_XWING, chiffrat: "anders"})
		}, connect.CodeAlreadyExists},
		{"Umschlag im Namen eines anderen", func(t *testing.T, kevin, _ string) *v1.Umschlag {
			return umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: kevin, absender: kevin, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH})
		}, connect.CodeInvalidArgument},
		{"Umschlag einer anderen Freigabe", func(t *testing.T, kevin, anna string) *v1.Umschlag {
			return umschlag(t, umschlagDaten{freigabe: id(2), empfaenger: kevin, absender: anna, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH})
		}, connect.CodeInvalidArgument},
		{"Umschlag für ein Nicht-Mitglied", func(t *testing.T, _, anna string) *v1.Umschlag {
			return umschlag(t, umschlagDaten{freigabe: freigabe1, empfaenger: id(77), absender: anna, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH})
		}, connect.CodeNotFound},
	} {
		t.Run("lehnt "+fall.name+" ab", func(t *testing.T) {
			ts := neuerTestServer(t)
			kevin, anna := ts.teilen(t)
			erwarteCode(t, ts.umschlagAblegen(anna.sitzung, freigabe1, fall.u(t, kevin.kontoID, anna.kontoID)), fall.code)
			u, err := ts.umschlaegeHolen(kevin.sitzung, freigabe1)
			if err != nil || len(u) != 1 || !bytes.Equal(u[0].GetInhalt(), umschlagVon(t, kevin.kontoID, kevin.kontoID).GetInhalt()) {
				t.Errorf("Kevins Umschläge = %v, %v; erwartet nur den ersten", u, err)
			}
		})
	}
}

func TestOperationen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.teilen(t)
	// Gleiche ID, gleiches Chiffrat: dieselbe Nummer.
	for range 2 {
		if nr, err := ts.operationAnhaengen(anna.sitzung, freigabe1, operation(2)); err != nil || nr != 2 {
			t.Fatalf("Anhängen = %d, %v; erwartet 2", nr, err)
		}
	}
	// KRITISCH: Gleiche ID mit anderem Inhalt oder von anderem Absender
	// ersetzt nichts.
	anders := operation(2)
	anders.Chiffrat = []byte("anders")
	_, err := ts.operationAnhaengen(anna.sitzung, freigabe1, anders)
	erwarteCode(t, err, connect.CodeAlreadyExists)
	_, err = ts.operationAnhaengen(kevin.sitzung, freigabe1, operation(2))
	erwarteCode(t, err, connect.CodeAlreadyExists)
	for _, fall := range []struct {
		name string
		op   *v1.NeueOperation
	}{
		{"ID im falschen Format", &v1.NeueOperation{OperationId: "x", Chiffrat: []byte("c")}},
		{"leeres Chiffrat", &v1.NeueOperation{OperationId: id(5)}},
		{"zu großes Chiffrat", &v1.NeueOperation{OperationId: id(5), Chiffrat: make([]byte, operationGrenze+1)}},
	} {
		_, err := ts.operationAnhaengen(anna.sitzung, freigabe1, fall.op)
		if connect.CodeOf(err) != connect.CodeInvalidArgument {
			t.Errorf("%s: Code = %v, erwartet invalid_argument", fall.name, connect.CodeOf(err))
		}
	}
	// Die größte erlaubte Operation geht.
	if _, err := ts.operationAnhaengen(anna.sitzung, freigabe1, &v1.NeueOperation{OperationId: id(6), Chiffrat: make([]byte, operationGrenze)}); err != nil {
		t.Errorf("größte Operation: %v", err)
	}
	if ids := ts.opIDs(t, kevin.sitzung); len(ids) != 3 {
		t.Errorf("Log = %v, erwartet 3 Operationen", ids)
	}
	_, err = ts.operationenHolen(kevin.sitzung, freigabe1, 0)
	erwarteCode(t, err, connect.CodeInvalidArgument)
}

// Ein Abruf liefert höchstens 100 Operationen; der nächste macht weiter.
func TestOperationenHolenInTeilen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, _ := ts.teilen(t)
	for i := 2; i <= operationenProAbruf+5; i++ {
		if _, err := ts.operationAnhaengen(kevin.sitzung, freigabe1, operation(i)); err != nil {
			t.Fatal(err)
		}
	}
	erst, err := ts.operationenHolen(kevin.sitzung, freigabe1, 1)
	if err != nil || len(erst) != operationenProAbruf || erst[len(erst)-1].GetNummer() != operationenProAbruf {
		t.Fatalf("erster Abruf = %d Operationen, %v", len(erst), err)
	}
	rest, err := ts.operationenHolen(kevin.sitzung, freigabe1, operationenProAbruf+1)
	if err != nil || len(rest) != 5 || rest[0].GetNummer() != operationenProAbruf+1 {
		t.Fatalf("zweiter Abruf = %d Operationen, %v", len(rest), err)
	}
}

// KRITISCH (ID8): Tageslimits für neue Freigaben und Operationen je Konto;
// das Konto, das an der Grenze ist, hindert andere nicht.
func TestFreigabenTageslimits(t *testing.T) {
	t.Run("neue Freigaben", func(t *testing.T) {
		ts := neuerTestServer(t)
		kevin, anna := ts.zweiPersonen(t)
		ts.mitBuendel(t, kevin, anna)
		anlegen := func(p personAngemeldet, n int) error {
			req := anlegenAnfrage(t, p.kontoID, p.kontoID)
			req.FreigabeId = id(n)
			req.Umschlaege[0] = umschlag(t, umschlagDaten{freigabe: id(n), empfaenger: p.kontoID, absender: p.kontoID, version: 1, stufe: v1.Stufe_STUFE_XWING})
			return ts.freigabeAnlegen(p.sitzung, req)
		}
		for i := range neueFreigabenProTag {
			if err := anlegen(kevin, i); err != nil {
				t.Fatal(err)
			}
		}
		erwarteCode(t, anlegen(kevin, 9999), connect.CodeResourceExhausted)
		erwarteCodeOderOK(t, anlegen(anna, 9999), 0)
		// Am nächsten Tag (mit neuer Sitzung) geht es wieder.
		ts.jetzt = ts.jetzt.AddDate(0, 0, 1)
		kevin.sitzung = ts.anmelden(t, "google-kevin", kevin.geraet).Sitzung.Token
		erwarteCodeOderOK(t, anlegen(kevin, 9998), 0)
	})
	t.Run("Operationen", func(t *testing.T) {
		ts := neuerTestServer(t)
		kevin, anna := ts.teilen(t)
		for i := range neueOperationenProTag {
			if _, err := ts.operationAnhaengen(kevin.sitzung, freigabe1, operation(10+i)); err != nil {
				t.Fatalf("Operation %d: %v", i, err)
			}
		}
		_, err := ts.operationAnhaengen(kevin.sitzung, freigabe1, operation(5))
		erwarteCode(t, err, connect.CodeResourceExhausted)
		ben := ts.person(t, "google-ben")
		ts.mitBuendel(t, ben)
		_, err = ts.mitgliedHinzufuegen(kevin.sitzung, freigabe1, ben.kontoID, umschlagVon(t, kevin.kontoID, ben.kontoID), operation(6))
		erwarteCode(t, err, connect.CodeResourceExhausted)
		if _, err := ts.operationAnhaengen(anna.sitzung, freigabe1, operation(7)); err != nil {
			t.Errorf("Anna: %v", err)
		}
	})
}
