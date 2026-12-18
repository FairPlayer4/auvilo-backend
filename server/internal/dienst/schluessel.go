package dienst

import (
	"context"
	"errors"
	"log/slog"

	"connectrpc.com/connect"

	v1 "github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1"
	"github.com/FairPlayer4/avlreminder-backend/server/gen/avlreminder/v1/avlreminderv1connect"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/freischaltung"
	"github.com/FairPlayer4/avlreminder-backend/server/internal/speicher"
)

// MaxBackup ist die größte erlaubte Backup-Größe. Ein echtes Backup hat etwa
// 1 KiB (Personen- und Tresor-Keyset); der Rest ist Luft für Schlüsselwechsel.
const MaxBackup = 16 << 10 // 16 KiB

// MaxXwingSchluessel ist die größte erlaubte Größe des verschlüsselten
// X-Wing-Schlüssels. Das private Keyset hat etwa 1,3 KiB (Tink legt den
// öffentlichen Schlüssel mit 1.216 Bytes mit ab), die Verschlüsselung 40 Bytes.
const MaxXwingSchluessel = 4 << 10 // 4 KiB

var _ avlreminderv1connect.SchluesselDienstHandler = (*schluesselDienst)(nil)

// BackupSpeichern legt das Backup des eigenen Kontos ab.
//
// KRITISCH:
//   - Die Konto-ID kommt aus der Sitzung, nie aus der Anfrage – ein Gerät kann
//     nur das Backup seines eigenen Kontos schreiben.
//   - Ein vorhandenes Backup ersetzen (erwartete Version > 0) darf nur ein
//     freigeschaltetes Gerät (E-B2b-13). Ein neues anlegen darf ein nicht
//     freigeschaltetes Gerät nur, wenn das Konto kein freigeschaltetes,
//     ungesperrtes Gerät hat (geprüft in der Transaktion des Speichers). Sonst
//     legte ein fremdes Gerät mit Google-Login ein Backup mit eigenem
//     Freischaltschlüssel an, solange das erste Gerät noch keins hochgeladen
//     hat, und schaltete sich damit frei. Wird es angenommen, ist das Gerät
//     danach freigeschaltet (Review-Lauf 9).
//   - Eine veraltete Version meldet failed_precondition, auch an ein nicht
//     freigeschaltetes Gerät: Es holt dann das Backup und schaltet sich mit dem
//     Wiederherstellungsschlüssel frei.
func (d *schluesselDienst) BackupSpeichern(ctx context.Context, req *connect.Request[v1.BackupSpeichernRequest]) (*connect.Response[v1.BackupSpeichernResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	chiffrat, erwartet, fs := req.Msg.GetChiffrat(), req.Msg.GetErwarteteVersion(), req.Msg.GetFreischaltschluessel()
	if len(chiffrat) == 0 || len(chiffrat) > MaxBackup || erwartet < 0 || len(fs) != freischaltung.SchluesselLaenge {
		return nil, connect.NewError(connect.CodeInvalidArgument, errors.New("Backup leer, größer als 16 KiB, Version negativ oder Freischaltschlüssel nicht 32 Bytes"))
	}
	frei, err := d.frei.istFreigeschaltet(ctx, id)
	if err != nil {
		return nil, err
	}
	if !frei && erwartet > 0 {
		slog.WarnContext(ctx, "Backup ersetzen von nicht freigeschaltetem Gerät abgelehnt", "geraet", id.GeraetID)
		return nil, errNichtFreigeschaltet()
	}
	ungeschuetztFuer := "" // freigeschaltet: keine Einschränkung
	if !frei {
		ungeschuetztFuer = id.GeraetID
	}
	version, err := d.speicher.BackupSpeichern(ctx, id.KontoID, chiffrat, fs, erwartet, ungeschuetztFuer, d.jetzt())
	if errors.Is(err, speicher.ErrKontoGeschuetzt) || errors.Is(err, speicher.ErrNichtGefunden) || errors.Is(err, speicher.ErrGeraetGesperrt) {
		slog.WarnContext(ctx, "Erstes Backup von nicht freigeschaltetem Gerät abgelehnt", "geraet", id.GeraetID)
		return nil, errNichtFreigeschaltet()
	}
	if errors.Is(err, speicher.ErrVersionVeraltet) {
		return nil, connect.NewError(connect.CodeFailedPrecondition, errors.New("Backup wurde inzwischen geändert – neu holen"))
	}
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	// Nur Größe und Version ins Log, nie das Chiffrat.
	slog.InfoContext(ctx, "Backup gespeichert", "geraet", id.GeraetID, "version", version, "bytes", len(chiffrat))
	return connect.NewResponse(&v1.BackupSpeichernResponse{Version: version}), nil
}

// BackupHolen liefert das Backup des eigenen Kontos.
func (d *schluesselDienst) BackupHolen(ctx context.Context, _ *connect.Request[v1.BackupHolenRequest]) (*connect.Response[v1.BackupHolenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	b, err := d.speicher.BackupHolen(ctx, id.KontoID)
	if errors.Is(err, speicher.ErrNichtGefunden) {
		return nil, connect.NewError(connect.CodeNotFound, errors.New("noch kein Backup"))
	}
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	return connect.NewResponse(&v1.BackupHolenResponse{Chiffrat: b.Chiffrat, Version: b.Version}), nil
}

// BackupLoeschen löscht das Backup des eigenen Kontos.
//
// KRITISCH: Nur ein freigeschaltetes Gerät (E-B2b-13).
func (d *schluesselDienst) BackupLoeschen(ctx context.Context, _ *connect.Request[v1.BackupLoeschenRequest]) (*connect.Response[v1.BackupLoeschenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	if err := d.speicher.BackupLoeschen(ctx, id.KontoID); err != nil {
		return nil, speicherFehler(ctx, err)
	}
	slog.InfoContext(ctx, "Backup gelöscht", "geraet", id.GeraetID)
	return connect.NewResponse(&v1.BackupLoeschenResponse{}), nil
}

// XwingSchluesselAblegen legt den verschlüsselten X-Wing-Schlüssel des eigenen
// Kontos ab (B3-9, Weg A in docs/b3-entwurf.md).
//
// KRITISCH:
//   - Nur ein freigeschaltetes Gerät (richtlinie.go): Wer nur den Google-Login
//     hat, legte sonst einen eigenen Schlüssel ab, bevor das erste Gerät es tut.
//     Lesen könnten die anderen Geräte ihn zwar nicht (falscher
//     Tresorschlüssel), aber der Platz wäre belegt.
//   - Nur einmal je Konto (Speicher): Gibt es schon einen, kommt
//     already_exists, und das Gerät übernimmt den vorhandenen.
func (d *schluesselDienst) XwingSchluesselAblegen(ctx context.Context, req *connect.Request[v1.XwingSchluesselAblegenRequest]) (*connect.Response[v1.XwingSchluesselAblegenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	chiffrat := req.Msg.GetChiffrat()
	if len(chiffrat) == 0 || len(chiffrat) > MaxXwingSchluessel {
		return nil, errUngueltig("chiffrat leer oder zu groß")
	}
	err = d.speicher.XwingSchluesselAblegen(ctx, id.KontoID, chiffrat)
	if errors.Is(err, speicher.ErrVergeben) {
		return nil, connect.NewError(connect.CodeAlreadyExists, errors.New("X-Wing-Schlüssel ist schon abgelegt – holen und übernehmen"))
	}
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	// Nur die Größe ins Log, nie das Chiffrat.
	slog.InfoContext(ctx, "X-Wing-Schlüssel abgelegt", "geraet", id.GeraetID, "bytes", len(chiffrat))
	return connect.NewResponse(&v1.XwingSchluesselAblegenResponse{}), nil
}

// XwingSchluesselHolen liefert den verschlüsselten X-Wing-Schlüssel des
// eigenen Kontos (nur freigeschaltete Geräte, richtlinie.go).
func (d *schluesselDienst) XwingSchluesselHolen(ctx context.Context, _ *connect.Request[v1.XwingSchluesselHolenRequest]) (*connect.Response[v1.XwingSchluesselHolenResponse], error) {
	id, err := identitaet(ctx)
	if err != nil {
		return nil, err
	}
	c, err := d.speicher.XwingSchluesselHolen(ctx, id.KontoID)
	if errors.Is(err, speicher.ErrNichtGefunden) {
		return nil, connect.NewError(connect.CodeNotFound, errors.New("noch kein X-Wing-Schlüssel"))
	}
	if err != nil {
		return nil, speicherFehler(ctx, err)
	}
	return connect.NewResponse(&v1.XwingSchluesselHolenResponse{Chiffrat: c}), nil
}
