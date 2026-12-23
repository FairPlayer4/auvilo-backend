package dienst

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"testing"

	"connectrpc.com/connect"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
)

// Vertrag des FreigabeDienst (E-B3e-9): proto/testvektoren/freigabendienst.json
// beschreibt Abläufe mit erwartetem Ergebnis. Dieser Test spielt sie gegen den
// Server, FreigabedienstVertragTest (client/protokoll) gegen die Attrappe, mit
// der die App ihre Tests macht. So kann keine Seite unbemerkt abweichen.

type vertragSchritt struct {
	Konto      string   `json:"konto"`
	Aufruf     string   `json:"aufruf"`
	Freigabe   int      `json:"freigabe"`
	Mitglieder []string `json:"mitglieder"`
	Operation  int      `json:"operation"`
	Inhalt     string   `json:"inhalt"`
	Groesse    *int     `json:"groesse"`
	Ab         int64    `json:"ab"`

	// Erwartet; nil bzw. leer = nichts dazu im Vertrag.
	Fehler    string   `json:"fehler"`
	Nummer    int64    `json:"nummer"`
	Log       []string `json:"log"`
	Freigaben []string `json:"freigaben"`
	Anzahl    int      `json:"anzahl"`
}

type vertragAblauf struct {
	Name     string           `json:"name"`
	Schritte []vertragSchritt `json:"schritte"`
}

func ladeVertrag(t *testing.T) []vertragAblauf {
	t.Helper()
	roh, err := os.ReadFile(filepath.Join("..", "..", "..", "proto", "testvektoren", "freigabendienst.json"))
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		Beschreibung string          `json:"beschreibung"`
		Ablaeufe     []vertragAblauf `json:"ablaeufe"`
	}
	// Unbekannte Felder sind ein Fehler: Sonst prüfte dieser Test etwas nicht,
	// was nur die Kotlin-Seite kennt.
	d := json.NewDecoder(strings.NewReader(string(roh)))
	d.DisallowUnknownFields()
	if err := d.Decode(&v); err != nil {
		t.Fatal(err)
	}
	if len(v.Ablaeufe) == 0 {
		t.Fatal("Vertrag ohne Abläufe")
	}
	return v.Ablaeufe
}

var vertragCodes = map[string]connect.Code{
	"":               0,
	"nicht_gefunden": connect.CodeNotFound,
	"vergeben":       connect.CodeAlreadyExists,
	"ungueltig":      connect.CodeInvalidArgument,
}

// vertragLauf führt die Schritte eines Ablaufs aus.
type vertragLauf struct {
	ts       *testServer
	personen map[string]personAngemeldet
}

// name übersetzt eine Konto-ID zurück in den Namen aus dem Vertrag.
func (l *vertragLauf) name(kontoID string) string {
	for n, p := range l.personen {
		if p.kontoID == kontoID {
			return n
		}
	}
	return kontoID
}

// zahl macht aus einer ID (id()) wieder die Zahl.
func zahl(t *testing.T, s string) int64 {
	t.Helper()
	n, err := strconv.ParseInt(s, 16, 64)
	if err != nil {
		t.Fatal(err)
	}
	return n
}

func (l *vertragLauf) schritt(t *testing.T, s vertragSchritt) (nummer int64, liste []string, anzahl int, err error) {
	t.Helper()
	ich, f := l.personen[s.Konto], id(s.Freigabe)
	op := &v1.NeueOperation{OperationId: id(1000 + s.Operation), Chiffrat: fmt.Appendf(nil, "operation-%d%s", s.Operation, s.Inhalt)}
	if s.Groesse != nil {
		op.Chiffrat = make([]byte, *s.Groesse)
	}
	umschlagFuer := func(name string) *v1.Umschlag {
		return umschlag(t, umschlagDaten{freigabe: f, empfaenger: l.personen[name].kontoID, absender: ich.kontoID, version: 1, stufe: v1.Stufe_STUFE_KLASSISCH})
	}
	switch s.Aufruf {
	case "anlegen":
		req := &v1.FreigabeAnlegenRequest{FreigabeId: f, ErsteOperation: op}
		for _, m := range s.Mitglieder {
			req.Mitglieder = append(req.Mitglieder, l.personen[m].kontoID)
			req.Umschlaege = append(req.Umschlaege, umschlagFuer(m))
		}
		err = l.ts.freigabeAnlegen(ich.sitzung, req)
	case "anhaengen":
		nummer, err = l.ts.operationAnhaengen(ich.sitzung, f, op)
	case "aufnehmen":
		nummer, err = l.ts.mitgliedHinzufuegen(ich.sitzung, f, l.personen[s.Mitglieder[0]].kontoID, umschlagFuer(s.Mitglieder[0]), op)
	case "holen":
		var ops []*v1.GespeicherteOperation
		ops, err = l.ts.operationenHolen(ich.sitzung, f, s.Ab)
		for _, o := range ops {
			liste = append(liste, fmt.Sprintf("%d %s %d", o.GetNummer(), l.name(o.GetAbsender()), zahl(t, o.GetOperationId())-1000))
		}
	case "auflisten":
		for _, u := range l.ts.freigabenAuflisten(t, ich.sitzung) {
			var namen []string
			for _, m := range u.GetMitglieder() {
				namen = append(namen, l.name(m))
			}
			liste = append(liste, fmt.Sprintf("%d %s %d", zahl(t, u.GetFreigabeId()), strings.Join(namen, ","), u.GetLetzteNummer()))
		}
	case "umschlaege":
		var u []*v1.Umschlag
		u, err = l.ts.umschlaegeHolen(ich.sitzung, f)
		anzahl = len(u)
	case "konto_loeschen":
		// Vormerken und nach der Frist endgültig löschen, wie im Lauf „aufraeumen“.
		if _, err = l.ts.kontoLoeschen(ich.sitzung); err == nil {
			err = l.ts.speicher.KontoEntfernen(context.Background(), ich.kontoID, l.ts.jetzt.AddDate(1, 0, 0))
		}
	default:
		t.Fatalf("unbekannter Aufruf %q", s.Aufruf)
	}
	return nummer, liste, anzahl, err
}

func TestVertragFreigabedienst(t *testing.T) {
	for _, ablauf := range ladeVertrag(t) {
		t.Run(ablauf.Name, func(t *testing.T) {
			ts := neuerTestServer(t)
			l := &vertragLauf{ts: ts, personen: map[string]personAngemeldet{}}
			for _, n := range []string{"anna", "ben", "carl"} {
				l.personen[n] = ts.person(t, "google-"+n)
				ts.mitBuendel(t, l.personen[n])
			}
			for i, s := range ablauf.Schritte {
				nummer, liste, anzahl, err := l.schritt(t, s)
				code, bekannt := vertragCodes[s.Fehler]
				if !bekannt {
					t.Fatalf("Schritt %d: unbekannter Fehler %q im Vertrag", i+1, s.Fehler)
				}
				if (err == nil) != (code == 0) || (err != nil && connect.CodeOf(err) != code) {
					t.Fatalf("Schritt %d (%s %s): Fehler = %v, erwartet %q", i+1, s.Konto, s.Aufruf, err, s.Fehler)
				}
				if erwartet := append(slices.Clone(s.Log), s.Freigaben...); nummer != s.Nummer || !slices.Equal(liste, erwartet) || anzahl != s.Anzahl {
					t.Fatalf("Schritt %d (%s %s): Nummer %d, Liste %q, Anzahl %d; erwartet %d, %q, %d",
						i+1, s.Konto, s.Aufruf, nummer, liste, anzahl, s.Nummer, erwartet, s.Anzahl)
				}
			}
		})
	}
}
