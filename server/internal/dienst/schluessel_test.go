package dienst

import (
	"bytes"
	"context"
	"testing"

	"connectrpc.com/connect"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/testhilfe"
)

func (ts *testServer) backupSpeichern(token string, chiffrat []byte, erwartet int64) (*v1.BackupSpeichernResponse, error) {
	return ts.backupSpeichernMit(token, chiffrat, fsOeffentlich(), erwartet)
}

func (ts *testServer) backupSpeichernMit(token string, chiffrat, freischaltschluessel []byte, erwartet int64) (*v1.BackupSpeichernResponse, error) {
	res, err := ts.backup.BackupSpeichern(context.Background(), mitSitzung(&v1.BackupSpeichernRequest{
		Chiffrat:             chiffrat,
		ErwarteteVersion:     erwartet,
		Freischaltschluessel: freischaltschluessel,
	}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg, nil
}

func (ts *testServer) backupHolen(token string) (*v1.BackupHolenResponse, error) {
	res, err := ts.backup.BackupHolen(context.Background(), mitSitzung(&v1.BackupHolenRequest{}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg, nil
}

func (ts *testServer) backupLoeschen(token string) error {
	_, err := ts.backup.BackupLoeschen(context.Background(), mitSitzung(&v1.BackupLoeschenRequest{}, token))
	return err
}

// Ablauf aus docs/b2-entwurf.md: Das erste Gerät legt das Backup an, das
// zweite Gerät desselben Kontos holt es.
func TestZweitesGeraetHoltDasBackupDesErsten(t *testing.T) {
	ts := neuerTestServer(t)
	handy, laptop := testhilfe.NeuesGeraet(t), testhilfe.NeuesGeraet(t)
	handySitzung := ts.anmelden(t, "google-kevin", handy).Sitzung.Token

	gespeichert, err := ts.backupSpeichern(handySitzung, []byte("chiffrat-1"), 0)
	if err != nil {
		t.Fatal(err)
	}
	if gespeichert.Version != 1 {
		t.Errorf("Version = %d, erwartet 1", gespeichert.Version)
	}

	laptopSitzung := ts.anmelden(t, "google-kevin", laptop).Sitzung.Token
	geholt, err := ts.backupHolen(laptopSitzung)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(geholt.Chiffrat, []byte("chiffrat-1")) || geholt.Version != 1 {
		t.Errorf("geholt = %q Version %d", geholt.Chiffrat, geholt.Version)
	}

	// Der Laptop ersetzt es mit der gesehenen Version, nachdem das Handy ihn
	// freigeschaltet hat (ohne: freischaltung_test.go).
	ts.geraetFreischaltenOK(t, handySitzung, laptop.ID())
	if v, err := ts.backupSpeichern(laptopSitzung, []byte("chiffrat-2"), 1); err != nil || v.Version != 2 {
		t.Errorf("Ersetzen: Version %v, Fehler %v", v, err)
	}
}

// Die Grenze aus schluessel.proto als eigene Zahl, nicht als MaxBackup: Sonst bliebe
// der Test grün, wenn jemand die Konstante im Dienst ändert.
const sechzehnKiB = 16 << 10

func TestBackupSpeichernPrueftDieAnfrage(t *testing.T) {
	ts := neuerTestServer(t)
	token := ts.anmelden(t, "google-kevin", testhilfe.NeuesGeraet(t)).Sitzung.Token

	t.Run("nimmt ein Backup von genau 16 KiB an", func(t *testing.T) {
		if _, err := ts.backupSpeichern(token, make([]byte, sechzehnKiB), 0); err != nil {
			t.Fatal(err)
		}
	})

	// Ein Ed25519-Schlüssel hat 32 Bytes (schluessel.proto); eigene Zahl wie oben.
	schluessel := fsOeffentlich()
	faelle := []struct {
		name       string
		chiffrat   []byte
		schluessel []byte
		erwartet   int64
	}{
		{"lehnt leeres Backup ab", nil, schluessel, 1},
		{"lehnt Backup über 16 KiB ab", make([]byte, sechzehnKiB+1), schluessel, 1},
		{"lehnt negative Version ab", []byte("chiffrat"), schluessel, -1},
		{"lehnt Backup ohne Freischaltschlüssel ab", []byte("chiffrat"), nil, 1},
		{"lehnt Freischaltschlüssel mit 31 Bytes ab", []byte("chiffrat"), make([]byte, 31), 1},
		{"lehnt Freischaltschlüssel mit 33 Bytes ab", []byte("chiffrat"), make([]byte, 33), 1},
	}
	for _, fall := range faelle {
		t.Run(fall.name, func(t *testing.T) {
			_, err := ts.backupSpeichernMit(token, fall.chiffrat, fall.schluessel, fall.erwartet)
			erwarteCode(t, err, connect.CodeInvalidArgument)
		})
	}

	// Schutz vor großen Anfragen (Kosten, Speicher): Connect lehnt sie ab, bevor der
	// Dienst sie sieht. Eigene Zahl statt MaxAnfrage, wie oben.
	t.Run("lehnt Anfrage über 64 KiB ab", func(t *testing.T) {
		_, err := ts.backupSpeichern(token, make([]byte, 64<<10), 1)
		erwarteCode(t, err, connect.CodeResourceExhausted)
	})

	// KRITISCH: Ein Gerät mit veraltetem Stand überschreibt nichts.
	t.Run("lehnt veraltete Version ab und behält das gespeicherte Backup", func(t *testing.T) {
		_, err := ts.backupSpeichern(token, []byte("veraltet"), 0)
		erwarteCode(t, err, connect.CodeFailedPrecondition)
		geholt, err := ts.backupHolen(token)
		if err != nil {
			t.Fatal(err)
		}
		if len(geholt.Chiffrat) != sechzehnKiB || geholt.Version != 1 {
			t.Errorf("Backup verändert: %d Bytes, Version %d", len(geholt.Chiffrat), geholt.Version)
		}
	})
}

func TestBackupHolenOhneBackupMeldetNichtGefunden(t *testing.T) {
	ts := neuerTestServer(t)
	token := ts.anmelden(t, "google-kevin", testhilfe.NeuesGeraet(t)).Sitzung.Token
	_, err := ts.backupHolen(token)
	erwarteCode(t, err, connect.CodeNotFound)
}

// KRITISCH: Jedes Konto sieht und schreibt nur sein eigenes Backup.
func TestBackupGehoertNurZumEigenenKonto(t *testing.T) {
	ts := neuerTestServer(t)
	kevin := ts.anmelden(t, "google-kevin", testhilfe.NeuesGeraet(t)).Sitzung.Token
	andere := ts.anmelden(t, "google-andere", testhilfe.NeuesGeraet(t)).Sitzung.Token
	if _, err := ts.backupSpeichern(kevin, []byte("kevins-backup"), 0); err != nil {
		t.Fatal(err)
	}

	t.Run("anderes Konto bekommt Kevins Backup nicht", func(t *testing.T) {
		_, err := ts.backupHolen(andere)
		erwarteCode(t, err, connect.CodeNotFound)
	})
	t.Run("eigenes Backup des anderen Kontos lässt Kevins unberührt", func(t *testing.T) {
		if _, err := ts.backupSpeichern(andere, []byte("anderes-backup"), 0); err != nil {
			t.Fatal(err)
		}
		geholt, err := ts.backupHolen(kevin)
		if err != nil {
			t.Fatal(err)
		}
		if string(geholt.Chiffrat) != "kevins-backup" || geholt.Version != 1 {
			t.Errorf("Kevins Backup = %q Version %d", geholt.Chiffrat, geholt.Version)
		}
	})
}

// Neuanfang vor echten Daten (docs/b2b-entwurf.md): Backup löschen, danach legt
// ein Gerät ein neues mit Version 0 an.
func TestBackupLoeschen(t *testing.T) {
	ts := neuerTestServer(t)
	kevin := ts.anmelden(t, "google-kevin", testhilfe.NeuesGeraet(t)).Sitzung.Token
	andere := ts.anmelden(t, "google-andere", testhilfe.NeuesGeraet(t)).Sitzung.Token
	if _, err := ts.backupSpeichern(kevin, []byte("alt"), 0); err != nil {
		t.Fatal(err)
	}
	if _, err := ts.backupSpeichern(andere, []byte("anderes-backup"), 0); err != nil {
		t.Fatal(err)
	}

	if err := ts.backupLoeschen(kevin); err != nil {
		t.Fatal(err)
	}
	t.Run("danach ist es weg", func(t *testing.T) {
		_, err := ts.backupHolen(kevin)
		erwarteCode(t, err, connect.CodeNotFound)
	})
	// KRITISCH: Gelöscht wird nur das Backup des eigenen Kontos.
	t.Run("das Backup des anderen Kontos bleibt", func(t *testing.T) {
		geholt, err := ts.backupHolen(andere)
		if err != nil || string(geholt.Chiffrat) != "anderes-backup" {
			t.Errorf("anderes Backup = %v, Fehler %v", geholt, err)
		}
	})
	t.Run("ein neues beginnt wieder mit Version 0", func(t *testing.T) {
		if _, err := ts.backupSpeichern(kevin, []byte("neu"), 0); err != nil {
			t.Fatal(err)
		}
	})
	t.Run("erneutes Löschen ist kein Fehler", func(t *testing.T) {
		if err := ts.backupLoeschen(andere); err != nil {
			t.Fatal(err)
		}
		if err := ts.backupLoeschen(andere); err != nil {
			t.Fatal(err)
		}
	})
}

func TestBackupVerlangtGueltigeSitzung(t *testing.T) {
	ts := neuerTestServer(t)
	handy, laptop := testhilfe.NeuesGeraet(t), testhilfe.NeuesGeraet(t)
	handySitzung := ts.anmelden(t, "google-kevin", handy).Sitzung.Token
	laptopSitzung := ts.anmelden(t, "google-kevin", laptop).Sitzung.Token
	ts.geraetFreischaltenOK(t, handySitzung, laptop.ID())
	if _, err := ts.backupSpeichern(laptopSitzung, []byte("chiffrat"), 0); err != nil {
		t.Fatal(err)
	}
	if _, err := ts.geraete.GeraetSperren(context.Background(), mitSitzung(&v1.GeraetSperrenRequest{GeraetId: handy.ID()}, laptopSitzung)); err != nil {
		t.Fatal(err)
	}

	faelle := []struct {
		name  string
		token string
	}{
		{"ohne Sitzung", ""},
		{"mit erfundener Sitzung", "erfunden"},
		{"mit Sitzung eines gesperrten Geräts", handySitzung},
	}
	for _, fall := range faelle {
		t.Run("Speichern lehnt ab "+fall.name, func(t *testing.T) {
			_, err := ts.backupSpeichern(fall.token, []byte("chiffrat"), 1)
			erwarteCode(t, err, connect.CodeUnauthenticated)
		})
		t.Run("Holen lehnt ab "+fall.name, func(t *testing.T) {
			_, err := ts.backupHolen(fall.token)
			erwarteCode(t, err, connect.CodeUnauthenticated)
		})
		t.Run("Löschen lehnt ab "+fall.name, func(t *testing.T) {
			erwarteCode(t, ts.backupLoeschen(fall.token), connect.CodeUnauthenticated)
		})
	}
	// Abgelehnte Aufrufe haben nichts verändert.
	if _, err := ts.backupHolen(laptopSitzung); err != nil {
		t.Errorf("Backup nach abgelehnten Aufrufen: %v", err)
	}
}

func (ts *testServer) xwingAblegen(token string, chiffrat []byte) error {
	_, err := ts.backup.XwingSchluesselAblegen(context.Background(), mitSitzung(&v1.XwingSchluesselAblegenRequest{Chiffrat: chiffrat}, token))
	return err
}

func (ts *testServer) xwingHolen(token string) ([]byte, error) {
	res, err := ts.backup.XwingSchluesselHolen(context.Background(), mitSitzung(&v1.XwingSchluesselHolenRequest{}, token))
	if err != nil {
		return nil, err
	}
	return res.Msg.GetChiffrat(), nil
}

// vierKiB (personen_test.go) ist auch die Grenze aus schluessel.proto.

// Weg A (docs/b3-entwurf.md): Das erste Gerät legt den X-Wing-Schlüssel ab,
// jedes weitere eigene Gerät holt ihn; ein zweites Ablegen ändert nichts.
func TestXwingSchluesselAblegenUndHolen(t *testing.T) {
	ts := neuerTestServer(t)
	handy, laptop := testhilfe.NeuesGeraet(t), testhilfe.NeuesGeraet(t)
	handySitzung := ts.anmelden(t, "google-kevin", handy).Sitzung.Token
	laptopSitzung := ts.anmelden(t, "google-kevin", laptop).Sitzung.Token
	ts.geraetFreischaltenOK(t, handySitzung, laptop.ID())
	anna := ts.anmelden(t, "google-anna", testhilfe.NeuesGeraet(t)).Sitzung.Token

	t.Run("ohne abgelegten Schlüssel meldet Holen not_found", func(t *testing.T) {
		_, err := ts.xwingHolen(handySitzung)
		erwarteCode(t, err, connect.CodeNotFound)
	})
	if err := ts.xwingAblegen(handySitzung, []byte("xwing-handy")); err != nil {
		t.Fatal(err)
	}
	t.Run("das zweite Gerät holt den Schlüssel des ersten", func(t *testing.T) {
		c, err := ts.xwingHolen(laptopSitzung)
		if err != nil || string(c) != "xwing-handy" {
			t.Errorf("geholt %q, Fehler %v", c, err)
		}
	})
	// KRITISCH: Nur einmal je Konto; wer zu spät kommt, übernimmt den
	// vorhandenen, statt ihn zu ersetzen.
	t.Run("zweites Ablegen meldet already_exists und behält den ersten", func(t *testing.T) {
		erwarteCode(t, ts.xwingAblegen(laptopSitzung, []byte("xwing-laptop")), connect.CodeAlreadyExists)
		if c, err := ts.xwingHolen(handySitzung); err != nil || string(c) != "xwing-handy" {
			t.Errorf("danach %q, Fehler %v", c, err)
		}
	})
	// KRITISCH: Die Konto-ID kommt aus der Sitzung.
	t.Run("ein anderes Konto bekommt Kevins Schlüssel nicht", func(t *testing.T) {
		_, err := ts.xwingHolen(anna)
		erwarteCode(t, err, connect.CodeNotFound)
	})
	t.Run("ein anderes Konto legt seinen eigenen ab", func(t *testing.T) {
		if err := ts.xwingAblegen(anna, []byte("xwing-anna")); err != nil {
			t.Fatal(err)
		}
		if c, err := ts.xwingHolen(handySitzung); err != nil || string(c) != "xwing-handy" {
			t.Errorf("Kevins danach %q, Fehler %v", c, err)
		}
	})
	// KRITISCH: Backup löschen (Neuanfang) nimmt ihn mit; danach geht ein neuer.
	t.Run("Backup löschen entfernt ihn, danach lässt sich ein neuer ablegen", func(t *testing.T) {
		if err := ts.backupLoeschen(handySitzung); err != nil {
			t.Fatal(err)
		}
		_, err := ts.xwingHolen(laptopSitzung)
		erwarteCode(t, err, connect.CodeNotFound)
		if c, err := ts.xwingHolen(anna); err != nil || string(c) != "xwing-anna" {
			t.Errorf("Annas danach %q, Fehler %v", c, err)
		}
		if err := ts.xwingAblegen(laptopSitzung, []byte("xwing-neu")); err != nil {
			t.Fatal(err)
		}
	})
}

func TestXwingSchluesselAblegenPrueftDieGroesse(t *testing.T) {
	faelle := []struct {
		name     string
		chiffrat []byte
		code     connect.Code // 0 = angenommen
	}{
		{"nimmt genau 4 KiB an", bytes.Repeat([]byte{1}, vierKiB), 0},
		{"lehnt 4 KiB und ein Byte ab", bytes.Repeat([]byte{1}, vierKiB+1), connect.CodeInvalidArgument},
		{"lehnt leeres Chiffrat ab", nil, connect.CodeInvalidArgument},
	}
	for _, fall := range faelle {
		t.Run(fall.name, func(t *testing.T) {
			ts := neuerTestServer(t)
			kevin := ts.anmelden(t, "google-kevin", testhilfe.NeuesGeraet(t)).Sitzung.Token
			erwarteCodeOderOK(t, ts.xwingAblegen(kevin, fall.chiffrat), fall.code)
			_, err := ts.xwingHolen(kevin)
			if fall.code == 0 {
				erwarteCodeOderOK(t, err, 0)
			} else {
				// Abgelehnt heißt: nichts abgelegt.
				erwarteCode(t, err, connect.CodeNotFound)
			}
		})
	}
}

func TestXwingSchluesselVerlangtGueltigeSitzung(t *testing.T) {
	ts := neuerTestServer(t)
	handy, laptop := testhilfe.NeuesGeraet(t), testhilfe.NeuesGeraet(t)
	handySitzung := ts.anmelden(t, "google-kevin", handy).Sitzung.Token
	laptopSitzung := ts.anmelden(t, "google-kevin", laptop).Sitzung.Token
	ts.geraetFreischaltenOK(t, handySitzung, laptop.ID())
	if _, err := ts.geraete.GeraetSperren(context.Background(), mitSitzung(&v1.GeraetSperrenRequest{GeraetId: handy.ID()}, laptopSitzung)); err != nil {
		t.Fatal(err)
	}
	for _, fall := range []struct{ name, token string }{
		{"ohne Sitzung", ""},
		{"mit erfundener Sitzung", "erfunden"},
		{"mit Sitzung eines gesperrten Geräts", handySitzung},
	} {
		t.Run("Ablegen lehnt ab "+fall.name, func(t *testing.T) {
			erwarteCode(t, ts.xwingAblegen(fall.token, []byte("xwing")), connect.CodeUnauthenticated)
		})
		t.Run("Holen lehnt ab "+fall.name, func(t *testing.T) {
			_, err := ts.xwingHolen(fall.token)
			erwarteCode(t, err, connect.CodeUnauthenticated)
		})
	}
	// Abgelehnte Aufrufe haben nichts abgelegt.
	_, err := ts.xwingHolen(laptopSitzung)
	erwarteCode(t, err, connect.CodeNotFound)
}
