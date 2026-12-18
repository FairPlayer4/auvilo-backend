package dienst

import (
	"bytes"
	"context"
	"fmt"
	"net/http"
	"strings"
	"testing"

	"connectrpc.com/connect"
	"google.golang.org/protobuf/proto"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
	"github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1/avlreminderv1connect"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/datensicherung"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/speicher"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/testhilfe"
)

// Bündel und Geräte-Log (personen.go). Die Signaturen sind hier Platzhalter:
// Der Server prüft sie nicht (das tun die Clients, client/protokoll).

func (ts *testServer) personen() avlreminderv1connect.PersonenDienstClient {
	return avlreminderv1connect.NewPersonenDienstClient(http.DefaultClient, ts.url)
}

// buendelBytes baut den Inhalt eines Bündels.
func buendelBytes(t *testing.T, kontoID string, version int64) []byte {
	t.Helper()
	b, err := proto.Marshal(&v1.BuendelInhalt{
		KontoId:            kontoID,
		Version:            version,
		Pruefen:            []byte("pruefen"),
		VerpackenKlassisch: []byte("verpacken"),
	})
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func (ts *testServer) buendelVeroeffentlichen(token string, inhalt, signatur []byte) error {
	_, err := ts.personen().BuendelVeroeffentlichen(context.Background(), mitSitzung(&v1.BuendelVeroeffentlichenRequest{
		Buendel: &v1.Buendel{Inhalt: inhalt, Signatur: signatur},
	}, token))
	return err
}

func (ts *testServer) buendelHolen(token, kontoID string) (*v1.Buendel, error) {
	res, err := ts.personen().BuendelHolen(context.Background(), mitSitzung(&v1.BuendelHolenRequest{KontoId: kontoID}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg.GetBuendel(), nil
}

// logInhalt baut den Inhalt eines Log-Eintrags.
func logInhalt(t *testing.T, kontoID string, nummer int64, geraetID string, art v1.GeraeteLogArt) []byte {
	t.Helper()
	b, err := proto.Marshal(&v1.GeraeteLogInhalt{KontoId: kontoID, Nummer: nummer, GeraetId: geraetID, Art: art})
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func (ts *testServer) logAnhaengen(token string, inhalt []byte) error {
	_, err := ts.geraete.GeraeteLogAnhaengen(context.Background(), mitSitzung(&v1.GeraeteLogAnhaengenRequest{
		Eintrag: &v1.GeraeteLogEintrag{Inhalt: inhalt, Signatur: []byte("signatur")},
	}, token))
	return err
}

func (ts *testServer) logHolen(token string, ab int64) ([]*v1.GeraeteLogEintrag, error) {
	res, err := ts.geraete.GeraeteLogHolen(context.Background(), mitSitzung(&v1.GeraeteLogHolenRequest{Ab: ab}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg.GetEintraege(), nil
}

// zweiPersonen meldet zwei Konten mit je einem (freigeschalteten) Gerät an.
func (ts *testServer) zweiPersonen(t *testing.T) (kevin, anna personAngemeldet) {
	t.Helper()
	for _, p := range []*personAngemeldet{&kevin, &anna} {
		p.geraet = testhilfe.NeuesGeraet(t)
	}
	k := ts.anmelden(t, "google-kevin", kevin.geraet)
	a := ts.anmelden(t, "google-anna", anna.geraet)
	kevin.sitzung, kevin.kontoID = k.Sitzung.Token, k.KontoId
	anna.sitzung, anna.kontoID = a.Sitzung.Token, a.KontoId
	return kevin, anna
}

// erwarteCodeOderOK: code 0 heißt „kein Fehler“.
func erwarteCodeOderOK(t *testing.T, err error, code connect.Code) {
	t.Helper()
	if code == 0 {
		if err != nil {
			t.Fatalf("Fehler %v, erwartet keiner", err)
		}
		return
	}
	erwarteCode(t, err, code)
}

type personAngemeldet struct {
	geraet           *testhilfe.Geraet
	sitzung, kontoID string
}

// Ablauf aus E-B3-3: Kevin veröffentlicht sein Bündel, Anna holt es mit der
// Konto-ID aus dem QR-Code und bekommt genau die Bytes, die Kevin signiert hat.
func TestBuendelVeroeffentlichenUndVonAnderemKontoHolen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.zweiPersonen(t)
	inhalt := buendelBytes(t, kevin.kontoID, 1)
	if err := ts.buendelVeroeffentlichen(kevin.sitzung, inhalt, []byte("signatur-1")); err != nil {
		t.Fatal(err)
	}
	b, err := ts.buendelHolen(anna.sitzung, kevin.kontoID)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(b.GetInhalt(), inhalt) || string(b.GetSignatur()) != "signatur-1" {
		t.Errorf("Bündel = %v, erwartet das veröffentlichte", b)
	}
	// Das eigene Bündel holen geht auch.
	if _, err := ts.buendelHolen(kevin.sitzung, kevin.kontoID); err != nil {
		t.Errorf("eigenes Bündel: %v", err)
	}
	// Anna hat keins.
	_, err = ts.buendelHolen(kevin.sitzung, anna.kontoID)
	erwarteCode(t, err, connect.CodeNotFound)
}

// KRITISCH (E-B3-1): Nur mit höherer Version; sonst bleibt das alte Bündel.
func TestBuendelNurMitHoehererVersion(t *testing.T) {
	for _, fall := range []struct {
		name    string
		version int64
		code    connect.Code // 0: erlaubt
	}{
		{"höhere Version ersetzt", 3, 0},
		{"lehnt gleiche Version ab", 2, connect.CodeFailedPrecondition},
		{"lehnt kleinere Version ab", 1, connect.CodeFailedPrecondition},
	} {
		t.Run(fall.name, func(t *testing.T) {
			ts := neuerTestServer(t)
			kevin, anna := ts.zweiPersonen(t)
			if err := ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, 2), []byte("alt")); err != nil {
				t.Fatal(err)
			}
			err := ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, fall.version), []byte("neu"))
			erwarteCodeOderOK(t, err, fall.code)
			want := "alt"
			if fall.code == 0 {
				want = "neu"
			}
			if b, err := ts.buendelHolen(anna.sitzung, kevin.kontoID); err != nil || string(b.GetSignatur()) != want {
				t.Errorf("Bündel danach = %v, Fehler %v; erwartet Signatur %q", b, err, want)
			}
		})
	}
}

// Tageskontingent (ID8): 20 neue Versionen je Konto und Tag; ein anderes
// Konto und der nächste Tag sind davon frei. Abgelehnte Anfragen zählen nicht.
func TestBuendelTageslimit(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.zweiPersonen(t)
	// Eine ungültige Anfrage verbraucht nichts.
	erwarteCode(t, ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, 0), []byte("s")), connect.CodeInvalidArgument)
	for v := int64(1); v <= 20; v++ {
		if err := ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, v), []byte("s")); err != nil {
			t.Fatalf("Version %d: %v", v, err)
		}
	}
	erwarteCode(t, ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, 21), []byte("s")), connect.CodeResourceExhausted)
	if err := ts.buendelVeroeffentlichen(anna.sitzung, buendelBytes(t, anna.kontoID, 1), []byte("s")); err != nil {
		t.Errorf("Anna: %v", err)
	}
	ts.jetzt = ts.jetzt.AddDate(0, 0, 1)
	kevin.sitzung = ts.anmelden(t, "google-kevin", kevin.geraet).Sitzung.Token
	if err := ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, 21), []byte("s")); err != nil {
		t.Errorf("am nächsten Tag: %v", err)
	}
}

// Die Grenzen aus personen.proto als eigene Zahlen, nicht als Konstanten
// des Dienstes: Sonst bliebe der Test grün, wenn jemand sie ändert.
const (
	vierKiB   = 4 << 10
	einKiB    = 1 << 10
	sigGrenze = 256
)

func TestBuendelVeroeffentlichenPrueftDieAnfrage(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.zweiPersonen(t)
	gross := func(n int) []byte {
		// Ein gültiges Bündel, das durch einen langen Schlüssel genau n Bytes hat.
		b := buendelBytes(t, kevin.kontoID, 1)
		inhalt := &v1.BuendelInhalt{}
		if err := proto.Unmarshal(b, inhalt); err != nil {
			t.Fatal(err)
		}
		inhalt.VerpackenXwing = make([]byte, n-len(b)-3) // 3 Bytes: Feldnummer und Länge
		b, _ = proto.Marshal(inhalt)
		if len(b) != n {
			t.Fatalf("Testbündel hat %d Bytes, erwartet %d", len(b), n)
		}
		return b
	}
	// Die Ablehnungen zuerst: Nach jeder hat Kevin weiter kein Bündel. Der
	// Erlaubnisfall zuletzt zeigt, dass die Grenze selbst noch gilt.
	for _, fall := range []struct {
		name     string
		inhalt   []byte
		signatur []byte
		code     connect.Code // 0: erlaubt
	}{
		{"lehnt leeren Inhalt ab", nil, []byte("s"), connect.CodeInvalidArgument},
		{"lehnt Inhalt über 4 KiB ab", gross(vierKiB + 1), []byte("s"), connect.CodeInvalidArgument},
		{"lehnt leere Signatur ab", buendelBytes(t, kevin.kontoID, 1), nil, connect.CodeInvalidArgument},
		{"lehnt Signatur über 256 Bytes ab", buendelBytes(t, kevin.kontoID, 1), make([]byte, sigGrenze+1), connect.CodeInvalidArgument},
		{"lehnt Inhalt ab, der kein Bündel ist", []byte{0xff}, []byte("s"), connect.CodeInvalidArgument},
		{"lehnt Version 0 ab", buendelBytes(t, kevin.kontoID, 0), []byte("s"), connect.CodeInvalidArgument},
		// KRITISCH: Ein Bündel nur für das eigene Konto.
		{"lehnt Bündel eines anderen Kontos ab", buendelBytes(t, anna.kontoID, 1), []byte("s"), connect.CodeInvalidArgument},
		{"lehnt Bündel ohne Konto-ID ab", buendelBytes(t, "", 1), []byte("s"), connect.CodeInvalidArgument},
		{"erlaubt: Inhalt genau 4 KiB, Signatur 256 Bytes", gross(vierKiB), make([]byte, sigGrenze), 0},
	} {
		t.Run(fall.name, func(t *testing.T) {
			err := ts.buendelVeroeffentlichen(kevin.sitzung, fall.inhalt, fall.signatur)
			erwarteCodeOderOK(t, err, fall.code)
			_, err = ts.buendelHolen(anna.sitzung, kevin.kontoID)
			if fall.code == 0 {
				erwarteCodeOderOK(t, err, 0)
				return
			}
			erwarteCode(t, err, connect.CodeNotFound)
			_, err = ts.buendelHolen(kevin.sitzung, anna.kontoID)
			erwarteCode(t, err, connect.CodeNotFound)
		})
	}
}

// buendelLeseSpion zählt, wie oft ein Bündel gelesen wird.
type buendelLeseSpion struct {
	speicher.Speicher
	gelesen int
}

func (s *buendelLeseSpion) BuendelHolen(ctx context.Context, kontoID string) (speicher.Buendel, error) {
	s.gelesen++
	return s.Speicher.BuendelHolen(ctx, kontoID)
}

// Eine Konto-ID im falschen Format erreicht den Speicher nicht (in Firestore
// wäre ein Schrägstrich ein anderer Pfad). Gegenprobe: Eine unbekannte ID im
// richtigen Format wird gelesen.
func TestBuendelHolenMitUngueltigerKontoIDLiestNichts(t *testing.T) {
	spion := &buendelLeseSpion{}
	ts := neuerTestServerMit(t, datensicherung.NeuerArbeitsspeicher(), 0, func(k *Konfiguration) {
		spion.Speicher = k.Speicher
		k.Speicher = spion
	})
	kevin, _ := ts.zweiPersonen(t)
	if err := ts.buendelVeroeffentlichen(kevin.sitzung, buendelBytes(t, kevin.kontoID, 1), []byte("s")); err != nil {
		t.Fatal(err)
	}
	for _, fall := range []struct {
		name  string
		id    string
		liest bool
	}{
		{"Gegenprobe: unbekannte ID im richtigen Format", strings.Repeat("0", 32), true},
		{"leer", "", false},
		{"Schrägstrich", kevin.kontoID[:16] + "/" + kevin.kontoID[17:], false},
		{"Großbuchstaben", strings.ToUpper(kevin.kontoID), false},
		{"zu kurz", kevin.kontoID[:31], false},
		{"zu lang", kevin.kontoID + "0", false},
	} {
		t.Run(fall.name, func(t *testing.T) {
			spion.gelesen = 0
			_, err := ts.buendelHolen(kevin.sitzung, fall.id)
			erwarteCode(t, err, connect.CodeNotFound)
			if (spion.gelesen > 0) != fall.liest {
				t.Errorf("Bündel %d-mal gelesen, erwartet gelesen = %v", spion.gelesen, fall.liest)
			}
		})
	}
}

const (
	frei     = v1.GeraeteLogArt_GERAETE_LOG_ART_FREIGESCHALTET
	gesperrt = v1.GeraeteLogArt_GERAETE_LOG_ART_GESPERRT
)

// Ablauf aus E-B3-2: Einträge nacheinander anhängen, ab einer Nummer holen.
func TestGeraeteLogAnhaengenUndHolen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.zweiPersonen(t)
	inhalte := [][]byte{
		logInhalt(t, kevin.kontoID, 1, kevin.geraet.ID(), frei),
		logInhalt(t, kevin.kontoID, 2, anna.geraet.ID(), frei),
		logInhalt(t, kevin.kontoID, 3, anna.geraet.ID(), gesperrt),
	}
	for _, inhalt := range inhalte {
		if err := ts.logAnhaengen(kevin.sitzung, inhalt); err != nil {
			t.Fatal(err)
		}
	}
	liste, err := ts.logHolen(kevin.sitzung, 2)
	if err != nil {
		t.Fatal(err)
	}
	if len(liste) != 2 || !bytes.Equal(liste[0].GetInhalt(), inhalte[1]) || !bytes.Equal(liste[1].GetInhalt(), inhalte[2]) {
		t.Errorf("ab 2: %d Einträge, erwartet Nummer 2 und 3", len(liste))
	}
	// Annas Log ist leer: Jedes Konto sieht nur sein eigenes.
	if liste, err := ts.logHolen(anna.sitzung, 1); err != nil || len(liste) != 0 {
		t.Errorf("Annas Log: %d Einträge, Fehler %v; erwartet leer", len(liste), err)
	}
}

func TestGeraeteLogHolenHoechstens100(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, _ := ts.zweiPersonen(t)
	for n := int64(1); n <= 101; n++ {
		err := ts.speicher.GeraeteLogAnhaengen(context.Background(), kevin.kontoID, speicher.LogEintrag{Nummer: n, Inhalt: []byte("i"), Signatur: []byte("s")})
		if err != nil {
			t.Fatal(err)
		}
	}
	for _, fall := range []struct {
		ab   int64
		want int
	}{{1, 100}, {101, 1}, {102, 0}} {
		t.Run(fmt.Sprintf("ab %d", fall.ab), func(t *testing.T) {
			if liste, err := ts.logHolen(kevin.sitzung, fall.ab); err != nil || len(liste) != fall.want {
				t.Errorf("%d Einträge, Fehler %v; erwartet %d", len(liste), err, fall.want)
			}
		})
	}
}

func TestGeraeteLogPrueftDieAnfrage(t *testing.T) {
	ts := neuerTestServer(t)
	kevin, anna := ts.zweiPersonen(t)
	if err := ts.logAnhaengen(kevin.sitzung, logInhalt(t, kevin.kontoID, 1, kevin.geraet.ID(), frei)); err != nil {
		t.Fatal(err)
	}
	id := kevin.geraet.ID()
	for _, fall := range []struct {
		name   string
		inhalt []byte
		code   connect.Code
	}{
		{"lehnt leeren Inhalt ab", nil, connect.CodeInvalidArgument},
		{"lehnt Inhalt über 1 KiB ab", append(logInhalt(t, kevin.kontoID, 2, id, frei), make([]byte, einKiB)...), connect.CodeInvalidArgument},
		{"lehnt Inhalt ab, der kein Eintrag ist", []byte{0xff}, connect.CodeInvalidArgument},
		// KRITISCH: Nur in das Log des eigenen Kontos.
		{"lehnt Eintrag eines anderen Kontos ab", logInhalt(t, anna.kontoID, 1, id, frei), connect.CodeInvalidArgument},
		{"lehnt Geräte-ID im falschen Format ab", logInhalt(t, kevin.kontoID, 2, strings.ToUpper(id), frei), connect.CodeInvalidArgument},
		{"lehnt unbekannte Art ab", logInhalt(t, kevin.kontoID, 2, id, v1.GeraeteLogArt_GERAETE_LOG_ART_UNSPECIFIED), connect.CodeInvalidArgument},
		{"lehnt doppelte Nummer ab", logInhalt(t, kevin.kontoID, 1, id, gesperrt), connect.CodeFailedPrecondition},
		{"lehnt Lücke ab", logInhalt(t, kevin.kontoID, 3, id, gesperrt), connect.CodeFailedPrecondition},
		{"lehnt Nummer über der Grenze ab", logInhalt(t, kevin.kontoID, 1001, id, gesperrt), connect.CodeResourceExhausted},
	} {
		t.Run(fall.name, func(t *testing.T) {
			erwarteCode(t, ts.logAnhaengen(kevin.sitzung, fall.inhalt), fall.code)
			for _, p := range []personAngemeldet{kevin, anna} {
				liste, err := ts.logHolen(p.sitzung, 1)
				if err != nil {
					t.Fatal(err)
				}
				if want := map[string]int{kevin.kontoID: 1, anna.kontoID: 0}[p.kontoID]; len(liste) != want {
					t.Errorf("Log danach: %d Einträge, erwartet %d", len(liste), want)
				}
			}
		})
	}
	t.Run("lehnt Holen ab Nummer 0 ab", func(t *testing.T) {
		_, err := ts.logHolen(kevin.sitzung, 0)
		erwarteCode(t, err, connect.CodeInvalidArgument)
	})
	t.Run("lehnt Signatur über 256 Bytes ab", func(t *testing.T) {
		_, err := ts.geraete.GeraeteLogAnhaengen(context.Background(), mitSitzung(&v1.GeraeteLogAnhaengenRequest{
			Eintrag: &v1.GeraeteLogEintrag{Inhalt: logInhalt(t, kevin.kontoID, 2, id, frei), Signatur: make([]byte, sigGrenze+1)},
		}, kevin.sitzung))
		erwarteCode(t, err, connect.CodeInvalidArgument)
	})
	t.Run("erlaubt: Signatur genau 256 Bytes", func(t *testing.T) {
		_, err := ts.geraete.GeraeteLogAnhaengen(context.Background(), mitSitzung(&v1.GeraeteLogAnhaengenRequest{
			Eintrag: &v1.GeraeteLogEintrag{Inhalt: logInhalt(t, kevin.kontoID, 2, id, frei), Signatur: make([]byte, sigGrenze)},
		}, kevin.sitzung))
		erwarteCodeOderOK(t, err, 0)
	})
}
