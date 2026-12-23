// Test-Client: spielt ein Gerät gegenüber dem Server – echte Google-Anmeldung
// im Browser, Geräteschlüssel in einer Datei, Schlüssel-Backup (B2),
// Datensicherung (B2b), Diagnose (docs/diagnose-entwurf.md), Kontakte und
// Geräte-Log (B3a, docs/b3-entwurf.md), Freigaben (B3b, nur klassisch).
//
//   ./gradlew :testclient:run --args="[--server URL] [--geraet NAME] anmelden"
//
// Geräteschlüssel, Sitzungen und Schlüssel liegen in
// %APPDATA%\avlreminder\testclient, die Client-Datei von Google in
// %APPDATA%\avlreminder – nie im Repo.
package com.avlreminder.testclient

import com.avlreminder.protokoll.AeltereSicherung
import com.avlreminder.protokoll.BuendelFehlt
import com.avlreminder.protokoll.BuendelRueckschritt
import com.avlreminder.protokoll.BuendelUngueltig
import com.avlreminder.protokoll.BuendelVersionVeraltet
import com.avlreminder.protokoll.FreigabeNichtGefunden
import com.avlreminder.protokoll.FreigabeUngueltig
import com.avlreminder.protokoll.Freigaben
import com.avlreminder.protokoll.FreigabenGrenze
import com.avlreminder.protokoll.Geraetelog
import com.avlreminder.protokoll.Identitaet
import com.avlreminder.protokoll.Logstand
import com.avlreminder.protokoll.LogstandAblage
import com.avlreminder.protokoll.Schluesselbund
import com.avlreminder.protokoll.FreigabeAktionUnzulaessig
import com.avlreminder.protokoll.HerabstufungNoetig
import com.avlreminder.protokoll.KontaktOhneXwing
import com.avlreminder.protokoll.LogGestoert
import com.avlreminder.protokoll.Personenbuendel
import com.avlreminder.protokoll.UmschlagNichtErlaubt
import com.avlreminder.protokoll.UmschlagUngueltig
import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.EigenesFeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.ElementHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.verbindung.ServerFreigaben
import com.avlreminder.protokoll.Kontakte
import com.avlreminder.protokoll.Kontaktcode
import com.avlreminder.protokoll.KontaktcodeUngueltig
import com.avlreminder.protokoll.LogNummerVergeben
import com.avlreminder.protokoll.LogRueckschritt
import com.avlreminder.protokoll.LogUngueltig
import com.avlreminder.protokoll.Personenschluessel
import com.avlreminder.schnittstelle.v1.GeraeteLogArt
import com.avlreminder.protokoll.CloudLoeschen
import com.avlreminder.protokoll.Diagnose
import com.avlreminder.protokoll.DiagnoseNichtFreigeschaltet
import com.avlreminder.protokoll.DiagnoseTageslimit
import com.avlreminder.protokoll.DiagnoseZuGross
import com.avlreminder.protokoll.Eingerichtet
import com.avlreminder.protokoll.Einrichtung
import com.avlreminder.protokoll.EinrichtungAbgebrochen
import com.avlreminder.protokoll.EntschluesselnFehlgeschlagen
import com.avlreminder.protokoll.GeraetNichtFreigeschaltet
import com.avlreminder.protokoll.Gesichert
import com.avlreminder.protokoll.NeueresSchema
import com.avlreminder.protokoll.SicherungTageslimit
import com.avlreminder.protokoll.KontoLoeschen
import com.avlreminder.protokoll.KontoLoeschung
import com.avlreminder.protokoll.LoeschungLaeuft
import com.avlreminder.protokoll.SicherungZuGross
import com.avlreminder.protokoll.Sicherungsablauf
import com.avlreminder.protokoll.Sicherungskopf
import com.avlreminder.protokoll.VersionVeraltet
import com.avlreminder.protokoll.Wiederhergestellt
import com.avlreminder.schnittstelle.v1.GeraeteAuflistenRequest
import com.avlreminder.verbindung.Anmeldung
import com.avlreminder.verbindung.AnmeldungAbgelehnt
import com.avlreminder.verbindung.GeraetGesperrt
import com.avlreminder.verbindung.KontoNichtFreigegeben
import com.avlreminder.verbindung.NichtAngemeldet
import com.avlreminder.verbindung.ServerBackupAblage
import com.avlreminder.verbindung.ServerDiagnoseAblage
import com.avlreminder.verbindung.ServerGeraete
import com.avlreminder.verbindung.ServerGeraeteLog
import com.avlreminder.verbindung.ServerPersonen
import com.avlreminder.verbindung.ServerXwingSchluessel
import com.avlreminder.verbindung.ServerKonto
import com.avlreminder.verbindung.ServerKontoLoeschen
import com.avlreminder.verbindung.ServerSicherungsAblage
import com.avlreminder.verbindung.Serverfehler
import com.avlreminder.verbindung.Verbindung
import com.avlreminder.verbindung.ergebnis
import com.avlreminder.verbindung.mitSitzung
import com.google.protobuf.ByteString
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

private const val HILFE = """Befehle:
  anmelden          mit Google anmelden (Browser); richtet beim ersten Gerät die
                    Schlüssel ein, auf weiteren Geräten holt es das Backup
  erneuern          Sitzung mit dem Geräteschlüssel erneuern
  geraete           Geräte des Kontos auflisten
  sperren <id>      Gerät sperren (eigenes Gerät = abmelden)
  freischalten <id> anderes Gerät des Kontos freischalten (E-B2b-13)
  schluessel        Fingerabdruck des Personenschlüssels zeigen
  sichern <datei>   Inhalt der Datei als Datensicherung hochladen (verschlüsselt)
  wiederherstellen <datei> [<version>]
                    neueste Datensicherung (oder die Fassung <version> aus
                    „fassungen“, R-4) holen und in die Datei schreiben
  fassungen         Fassungen der Datensicherung auf dem Server auflisten (R-4)
  sicherung-loeschen
                    Datensicherung des Kontos mit allen Fassungen löschen
  schluessel-loeschen
                    Schlüssel-Backup des Kontos löschen (lokale Schlüssel bleiben)
  cloud-loeschen    wie „Cloud-Daten löschen“ in der App: beide Backups löschen
                    und alle Geräte des Kontos sperren, dieses zuletzt
  konto-loeschen    Konto mit allen Daten auf dem Server löschen (B1); ein nicht
                    freigeschaltetes Gerät beantragt nur (Löschen nach 7 Tagen).
                    Nach dem Löschen vergisst der Test-Client dieses Gerät.
  konto-loeschen-abbrechen
                    beantragte Löschung abbrechen (nur freigeschaltetes Gerät)
  diagnose-senden   eine Test-Diagnose ohne Inhalte senden (Konto muss
                    freigeschaltet sein, infra: diagnose_konten)
  kontakt-zeigen    eigene Kontaktzeile zeigen (Inhalt des QR-Codes, E-B3-3)
  kontakt-hinzufuegen <zeile>
                    Kontaktzeile einer anderen Person annehmen; holt ihr Bündel
                    und prüft es gegen den Fingerabdruck
  kontakte          Kontakte mit Fingerabdruck und Bündel-Version auflisten
  kontakt-aktualisieren <konto-id> [--ohne-xwing]
                    Bündel eines Kontakts neu holen und prüfen; mit --ohne-xwing auch,
                    wenn sein X-Wing-Schlüssel weggefallen ist (dann nur klassisch)
  geraete-log       Geräte-Log prüfen und mit der Geräteliste vergleichen (E-B3-2)
  freigabe-anlegen <konto-id>...
                    Freigabe mit diesen Kontakten anlegen (klassisch, der
                    Test-Client kann kein X-Wing)
  freigaben         eigene Freigaben auflisten
  freigabe <id>     Freigabe öffnen und prüfen: Stufe, Mitglieder, Operationen
  freigabe-aufnehmen <id> <konto-id>
                    Kontakt in die Freigabe aufnehmen
  freigabe-schreiben <id> <text>
                    Feld „notiz“ setzen (wie freigabe-feld <id> notiz <text>)
  freigabe-eigenes <id> <pfad> [<text>]
                    Feld nur für dieses Konto setzen, z. B. erledigt/2026-12-22/1; ohne Text zurücknehmen
  freigabe-feld <id> <pfad> <text>
                    Feld setzen (Last-Writer-Wins, nur Testdaten)
  freigabe-element <id> <liste> <element-id> <text>
                    Element in eine Liste aufnehmen oder seinen Wert ändern
  freigabe-entfernen <id> <liste> <element-id>
                    Element entfernen (nur die Hinzufügungen, die das Gerät sieht)
  freigabe-herabstufen <id>
                    Herabstufung einer X-Wing-Freigabe beantragen (E-B3-5)
  freigabe-zustimmen <id> <operation-id>
                    der Herabstufung zustimmen
Schalter:
  --server URL      Adresse des Servers (Standard http://localhost:8080)
  --geraet NAME     simuliertes Gerät (mehrere Namen = mehrere Geräte; Standard pc)
  --ordner PFAD     Ordner mit client_secret_*.json (Standard %APPDATA%\avlreminder)"""

fun main(args: Array<String>) {
    try {
        runBlocking { ausfuehren(args.toList()) }
        // OkHttp hält seine Threads nach der letzten Anfrage noch eine Minute offen;
        // ohne exitProcess würde die JVM so lange warten.
        exitProcess(0)
    } catch (e: Bedienfehler) {
        System.err.println("Fehler: ${e.message}")
        exitProcess(1)
    } catch (e: Serverfehler) {
        System.err.println("Fehler: ${e.message}")
        exitProcess(1)
    } catch (_: GeraetNichtFreigeschaltet) {
        System.err.println(
            "Fehler: Dieses Gerät ist noch nicht freigeschaltet - auf einem freigeschalteten Gerät " +
                "\"freischalten <id>\" ausführen oder bei \"anmelden\" den Wiederherstellungsschlüssel eingeben.",
        )
        exitProcess(1)
    } catch (e: KontoNichtFreigegeben) {
        System.err.println(
            "Fehler: Dieses Google-Konto ist für den Server nicht freigegeben. " +
                "Zum Freigeben diese Kennung an Kevin geben: ${e.kennung ?: "(nicht mitgeschickt)"}",
        )
        exitProcess(1)
    } catch (e: EinrichtungAbgebrochen) {
        System.err.println("Einrichtung abgebrochen: ${e.message}")
        exitProcess(1)
    } catch (e: Exception) {
        // Erwartete Meldungen des Sicherungsablaufs (protokoll) ohne Stacktrace.
        if (e is VersionVeraltet || e is AeltereSicherung || e is NeueresSchema || e is SicherungZuGross || e is SicherungTageslimit ||
            e is EntschluesselnFehlgeschlagen || e is DiagnoseTageslimit || e is DiagnoseZuGross ||
            e is NichtAngemeldet || e is AnmeldungAbgelehnt || e is GeraetGesperrt || e is LoeschungLaeuft ||
            e is KontaktcodeUngueltig || e is BuendelFehlt || e is BuendelVersionVeraltet || e is LogNummerVergeben ||
            e is FreigabeNichtGefunden || e is FreigabenGrenze || e is HerabstufungNoetig || e is FreigabeAktionUnzulaessig
        ) {
            System.err.println("Fehler: ${e.message}")
            exitProcess(1)
        }
        // Prüfungen aus B3, die auf einen manipulierten Server oder eine veränderte
        // Ablage deuten: deutlich melden, ohne Stacktrace.
        if (e is BuendelUngueltig || e is BuendelRueckschritt || e is LogUngueltig || e is LogRueckschritt ||
            e is UmschlagUngueltig || e is UmschlagNichtErlaubt || e is FreigabeUngueltig || e is LogGestoert
        ) {
            System.err.println("WARNUNG, Prüfung fehlgeschlagen: ${e.message}")
            exitProcess(3)
        }
        // Alles andere ist ein Programmfehler: Stacktrace, und exitProcess, damit
        // die JVM nicht auf die Threads von OkHttp wartet.
        e.printStackTrace()
        exitProcess(2)
    }
}

private suspend fun ausfuehren(args: List<String>) {
    var server = "http://localhost:8080"
    var name = "pc"
    var ordner = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "avlreminder")
    val rest = mutableListOf<String>()
    val it = args.iterator()
    while (it.hasNext()) {
        when (val a = it.next()) {
            "--server" -> server = wert(it, a)
            "--geraet" -> name = wert(it, a)
            "--ordner" -> ordner = File(wert(it, a))
            "-h", "--hilfe" -> return println(HILFE)
            else -> rest += a
        }
    }
    pruefeServer(server)
    val werkzeug = Werkzeug(Verbindung(server.trimEnd('/')), Ablage(File(ordner, "testclient")), ordner, name)
    when {
        rest == listOf("anmelden") -> werkzeug.anmelden()
        rest == listOf("erneuern") -> werkzeug.erneuern()
        rest == listOf("geraete") -> werkzeug.geraete()
        rest.size == 2 && rest[0] == "sperren" -> werkzeug.sperren(rest[1])
        rest.size == 2 && rest[0] == "freischalten" -> werkzeug.freischalten(rest[1])
        rest == listOf("schluessel") -> werkzeug.schluessel()
        rest.size == 2 && rest[0] == "sichern" -> werkzeug.sichern(File(rest[1]))
        rest.size == 2 && rest[0] == "wiederherstellen" -> werkzeug.wiederherstellen(File(rest[1]))
        rest.size == 3 && rest[0] == "wiederherstellen" -> werkzeug.fassungEinspielen(File(rest[1]), version(rest[2]))
        rest == listOf("fassungen") -> werkzeug.fassungen()
        rest == listOf("sicherung-loeschen") -> werkzeug.sicherungLoeschen()
        rest == listOf("schluessel-loeschen") -> werkzeug.schluesselLoeschen()
        rest == listOf("cloud-loeschen") -> werkzeug.cloudLoeschen()
        rest == listOf("diagnose-senden") -> werkzeug.diagnoseSenden()
        rest == listOf("konto-loeschen") -> werkzeug.kontoLoeschen()
        rest == listOf("konto-loeschen-abbrechen") -> werkzeug.kontoLoeschenAbbrechen()
        rest == listOf("kontakt-zeigen") -> werkzeug.kontaktZeigen()
        rest.size == 2 && rest[0] == "kontakt-hinzufuegen" -> werkzeug.kontaktHinzufuegen(rest[1])
        rest == listOf("kontakte") -> werkzeug.kontakte()
        rest.size == 2 && rest[0] == "kontakt-aktualisieren" -> werkzeug.kontaktAktualisieren(rest[1], ohneXwing = false)
        rest.size == 3 && rest[0] == "kontakt-aktualisieren" && rest[2] == "--ohne-xwing" -> werkzeug.kontaktAktualisieren(rest[1], ohneXwing = true)
        rest == listOf("geraete-log") -> werkzeug.geraeteLog()
        rest.size >= 2 && rest[0] == "freigabe-anlegen" -> werkzeug.freigabeAnlegen(rest.drop(1))
        rest == listOf("freigaben") -> werkzeug.freigaben()
        rest.size == 2 && rest[0] == "freigabe" -> werkzeug.freigabe(rest[1])
        rest.size == 3 && rest[0] == "freigabe-aufnehmen" -> werkzeug.freigabeAufnehmen(rest[1], rest[2])
        rest.size >= 3 && rest[0] == "freigabe-schreiben" -> werkzeug.freigabeFeld(rest[1], "notiz", rest.drop(2).joinToString(" "))
        rest.size in 3..4 && rest[0] == "freigabe-eigenes" -> werkzeug.freigabeEigenes(rest[1], rest[2], rest.getOrElse(3) { "" })
        rest.size >= 4 && rest[0] == "freigabe-feld" -> werkzeug.freigabeFeld(rest[1], rest[2], rest.drop(3).joinToString(" "))
        rest.size >= 5 && rest[0] == "freigabe-element" -> werkzeug.freigabeElement(rest[1], rest[2], rest[3], rest.drop(4).joinToString(" "))
        rest.size == 4 && rest[0] == "freigabe-entfernen" -> werkzeug.freigabeEntfernen(rest[1], rest[2], rest[3])
        rest.size == 2 && rest[0] == "freigabe-herabstufen" -> werkzeug.freigabeHerabstufen(rest[1])
        rest.size == 3 && rest[0] == "freigabe-zustimmen" -> werkzeug.freigabeZustimmen(rest[1], rest[2])
        else -> {
            println(HILFE)
            throw Bedienfehler(if (rest.isEmpty()) "Befehl fehlt" else "unbekannter Befehl: ${rest.joinToString(" ")}")
        }
    }
}

/** Sitzungs-Token gehen nur über HTTPS hinaus; unverschlüsselt nur zum eigenen Rechner. */
private fun pruefeServer(server: String) {
    val uri = try {
        URI(server)
    } catch (_: URISyntaxException) {
        throw Bedienfehler("--server: keine gültige Adresse")
    }
    val lokal = uri.host in setOf("localhost", "127.0.0.1", "[::1]")
    if (uri.scheme != "https" && !(uri.scheme == "http" && lokal)) {
        throw Bedienfehler("--server: nur https, http nur für localhost")
    }
}

private fun wert(it: Iterator<String>, schalter: String): String =
    if (it.hasNext()) it.next() else throw Bedienfehler("$schalter braucht einen Wert")

/** Eine Fassung aus „fassungen“; 0 und Unsinn lehnt schon die Eingabe ab. */
private fun version(text: String): Long =
    text.toLongOrNull()?.takeIf { it > 0 } ?: throw Bedienfehler("Version: eine Zahl aus „fassungen“, größer als 0")

private class Werkzeug(
    private val verbindung: Verbindung,
    private val ablage: Ablage,
    private val googleOrdner: File,
    private val name: String,
) {
    private fun anmeldung() = Anmeldung(verbindung, ablage.geraet(name), ablage.sitzungsAblage(name))

    suspend fun anmelden() {
        val anmeldung = anmeldung()
        val versuch = anmeldung.versuch()
        val angemeldet = anmeldung.anmelden(versuch, googleIdToken(GoogleClient.aus(googleOrdner), versuch.nonce, verbindung.http))
        val antwort = angemeldet.sitzung
        println("Angemeldet: Konto ${antwort.kontoId}, Gerät ${antwort.geraetId}" + if (angemeldet.neuesKonto) " (neues Konto)" else "")
        if (!angemeldet.freigeschaltet) println("Dieses Gerät ist noch nicht freigeschaltet.")
        angemeldet.loeschenAb?.let(::zeigeLoeschung)

        val ergebnis = Einrichtung(
            antwort.kontoId,
            antwort.geraetId,
            angemeldet.freigeschaltet,
            ServerBackupAblage(verbindung, antwort.token),
            ServerGeraete(verbindung, antwort.token),
            ablage.lokal(name, antwort.kontoId),
            frageSchluessel = {
                print("Wiederherstellungsschlüssel (leer = Abbruch): ")
                readlnOrNull()?.takeIf { it.isNotBlank() }
            },
            zeigeWiederherstellung = { schluessel ->
                println()
                println("Neue Schlüssel erzeugt. Diesen Wiederherstellungsschlüssel aufschreiben -")
                println("ohne ihn sind die Daten weg, wenn alle Geräte verloren sind:")
                println()
                println("    ${schluessel.alsText()}")
                println()
                print("Aufgeschrieben? \"ja\" eingeben (sonst Abbruch): ")
                readlnOrNull()?.trim()?.lowercase() == "ja"
            },
            meldung = ::println,
        ).ausfuehren()
        when (ergebnis) {
            is Eingerichtet.Neu -> println("Schlüssel eingerichtet, Backup hochgeladen.")
            is Eingerichtet.AusBackup -> println("Schlüssel aus dem Backup übernommen.")
            is Eingerichtet.Vorhanden -> println("Schlüssel sind auf diesem Gerät schon eingerichtet.")
        }
        println("Fingerabdruck: ${ergebnis.bund.person.oeffentlich.fingerabdruck()}")
        // Neu und AusBackup heißen: Das Gerät ist jetzt freigeschaltet.
        if (ergebnis !is Eingerichtet.Vorhanden || ergebnis.freigeschaltet) {
            teilenEinrichten(ablage.sitzung(name), ergebnis.bund)
        }
    }

    /**
     * Nach der Einrichtung (B3a): das eigene Bündel veröffentlichen (E-B3-1) und
     * dieses Gerät ins Geräte-Log eintragen (E-B3-2); beides nur, wenn es fehlt.
     * Bestehende Geräte holen so beim ersten Anmelden mit B3 ihren Eintrag nach.
     */
    private suspend fun teilenEinrichten(s: GespeicherteSitzung, bund: Schluesselbund) {
        val buendel = identitaet(s, bund).einrichten().buendel
        println("Bündel Version ${buendel.version} veröffentlicht, Gerät im Geräte-Log.")
    }

    /**
     * Geräte-Log, X-Wing-Schlüssel und Bündel dieses Kontos ([Identitaet], B3d-1).
     * X-Wing kann der Test-Client nicht; er trägt sich als klassisch ein.
     */
    private fun identitaet(s: GespeicherteSitzung, bund: Schluesselbund) = Identitaet(
        s.kontoId, s.geraetId, bund,
        ServerGeraeteLog(verbindung, s.token), ServerPersonen(verbindung, s.token), ServerXwingSchluessel(verbindung, s.token),
        xwing = null,
        stand = object : LogstandAblage {
            override fun laden() = ablage.logstand(name, s.kontoId)

            override fun speichern(stand: Logstand?) = ablage.logstandSpeichern(name, s.kontoId, stand)
        },
    )

    private fun bund(s: GespeicherteSitzung): Schluesselbund =
        (ablage.schluessel(name, s.kontoId) ?: throw Bedienfehler("Auf diesem Gerät sind noch keine Schlüssel - zuerst anmelden.")).bund

    private fun person(s: GespeicherteSitzung): Personenschluessel = bund(s).person

    suspend fun erneuern() {
        val anmeldung = anmeldung()
        val sitzung = anmeldung.erneuern()
        println("Sitzung erneuert, gültig bis ${Instant.ofEpochSecond(sitzung.laeuftAbUnix)}")
        anmeldung.loeschenAb?.let(::zeigeLoeschung)
    }

    suspend fun geraete() {
        val s = ablage.sitzung(name)
        val liste = verbindung.geraete.geraeteAuflisten(GeraeteAuflistenRequest.getDefaultInstance(), mitSitzung(s.token)).ergebnis()
        for (g in liste.geraeteList) {
            val merkmale = listOfNotNull(
                "gesperrt".takeIf { g.gesperrt },
                "nicht freigeschaltet".takeIf { !g.freigeschaltet },
                "dieses Gerät".takeIf { g.diesesGeraet },
            )
            println("${g.geraetId}  seit ${Instant.ofEpochSecond(g.angemeldetAm.seconds)}" + if (merkmale.isEmpty()) "" else "  (${merkmale.joinToString()})")
        }
        if (liste.hasLoeschenAb()) zeigeLoeschung(Instant.ofEpochSecond(liste.loeschenAb.seconds, liste.loeschenAb.nanos.toLong()))
    }

    suspend fun sperren(geraetId: String) {
        val s = ablage.sitzung(name)
        val bund = ablage.schluessel(name, s.kontoId)?.bund
        if (geraetId == s.geraetId) {
            // Erst ins Log: Danach gilt die Sitzung nicht mehr. Ein nicht
            // freigeschaltetes Gerät darf nicht ins Log, sich aber sperren.
            if (bund != null) identitaet(s, bund).diesesGeraetSperren()
            ServerGeraete(verbindung, s.token).sperren(geraetId)
            return println("Dieses Gerät ist gesperrt (abgemeldet).")
        }
        ServerGeraete(verbindung, s.token).sperren(geraetId)
        if (bund != null) identitaet(s, bund).anderesGeraet(geraetId, GeraeteLogArt.GERAETE_LOG_ART_GESPERRT)
        println("Gerät $geraetId gesperrt" + if (bund != null) " und im Geräte-Log eingetragen." else ".")
    }

    suspend fun freischalten(geraetId: String) {
        val s = ablage.sitzung(name)
        ServerGeraete(verbindung, s.token).freischalten(geraetId)
        // E-B3-2: Das freischaltende Gerät signiert den Eintrag.
        identitaet(s, bund(s)).anderesGeraet(geraetId, GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET)
        println("Gerät $geraetId freigeschaltet und im Geräte-Log eingetragen.")
    }

    suspend fun kontaktZeigen() {
        val s = ablage.sitzung(name)
        val buendel = identitaet(s, bund(s)).einrichten().buendel
        println("Kontaktzeile (beim Gegenüber mit \"kontakt-hinzufuegen\" eingeben):")
        println()
        println("    ${Kontaktcode(s.kontoId, buendel.fingerabdruck).text}")
        println()
        println("Fingerabdruck: ${buendel.fingerabdruck}  (Bündel Version ${buendel.version})")
    }

    suspend fun kontaktHinzufuegen(zeile: String) {
        val s = ablage.sitzung(name)
        val ergebnis = try {
            kontakteVon(s).hinzufuegen(Kontaktcode.lesen(zeile))
        } catch (e: KontaktOhneXwing) {
            throw Bedienfehler("${e.message}. Zustimmen mit \"kontakt-aktualisieren ${e.kontoId} --ohne-xwing\".")
        }
        val b = ergebnis.buendel
        when (ergebnis) {
            is Kontakte.Hinzugefuegt.Neu -> println("Kontakt ${b.kontoId} aufgenommen.")
            is Kontakte.Hinzugefuegt.Bekannt -> println("Kontakt ${b.kontoId} war schon bekannt; Bündel geprüft.")
            is Kontakte.Hinzugefuegt.Ersetzt ->
                println("Kontakt ${b.kontoId} hat neue Schlüssel (vorher ${ergebnis.alterFingerabdruck}); der neue Scan gilt.")
        }
        println("Fingerabdruck: ${b.fingerabdruck}  (Bündel Version ${b.version}${if (b.kannXwing) ", X-Wing" else ", klassisch"})")
        println("Nicht vergessen: Das Gegenüber muss auch diese Zeile scannen (\"kontakt-zeigen\").")
    }

    fun kontakte() {
        val s = ablage.sitzung(name)
        val alle = Kontakte(s.kontoId, ablage.kontakte(name, s.kontoId), ServerPersonen(verbindung, s.token)).alle()
        if (alle.isEmpty()) return println("Noch keine Kontakte.")
        for (b in alle) println("${b.kontoId}  ${b.fingerabdruck}  Version ${b.version}  ${if (b.kannXwing) "X-Wing" else "klassisch"}")
    }

    suspend fun kontaktAktualisieren(kontoId: String, ohneXwing: Boolean) {
        val s = ablage.sitzung(name)
        val b = try {
            kontakteVon(s).aktualisieren(kontoId, ohneXwing)
        } catch (e: KontaktOhneXwing) {
            throw Bedienfehler("${e.message}. Neue Freigaben wären nur klassisch verschlüsselt. Einverstanden? Dann mit \"--ohne-xwing\" wiederholen.")
        } catch (_: NoSuchElementException) {
            throw Bedienfehler("Kein Kontakt $kontoId - siehe \"kontakte\".")
        }
        println("Kontakt ${b.kontoId}: Bündel Version ${b.version} geprüft.")
    }

    suspend fun geraeteLog() {
        val s = ablage.sitzung(name)
        val log = Geraetelog.holen(ServerGeraeteLog(verbindung, s.token), s.kontoId, person(s).oeffentlich, ablage.logstand(name, s.kontoId))
        ablage.logstandSpeichern(name, s.kontoId, log.stand)
        if (log.eintraege.isEmpty()) println("Das Geräte-Log ist leer.")
        for (e in log.eintraege) {
            val art = if (e.art == GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET) "freigeschaltet" else "gesperrt"
            println("${e.nummer}  ${e.geraetId}  $art" + if (e.kannXwing) "  (X-Wing)" else "")
        }
        val abweichung = log.abweichungen(ServerGeraete(verbindung, s.token).liste().freigeschaltet)
        if (abweichung.keine) return println("Geräteliste des Servers und Geräte-Log stimmen überein.")
        // E-B3-2: Hinweis, aber das Gerät folgt der Liste nicht.
        for (g in abweichung.nurServer) println("WARNUNG: $g ist laut Server freigeschaltet, steht aber nicht so im Geräte-Log.")
        for (g in abweichung.nurLog) println("Hinweis: $g steht im Geräte-Log als freigeschaltet, der Server führt es nicht so.")
    }

    private fun kontakteVon(s: GespeicherteSitzung) =
        Kontakte(s.kontoId, ablage.kontakte(name, s.kontoId), ServerPersonen(verbindung, s.token))

    // --- Freigaben (B3b) ---------------------------------------------------

    /**
     * Die Freigaben-Abläufe für dieses Gerät. Bündel der anderen kommen nur aus
     * den Kontakten (geprüft per Fingerabdruck); X-Wing kann der Test-Client nicht.
     */
    private suspend fun freigabenVon(s: GespeicherteSitzung): Freigaben {
        val person = person(s)
        val eigenes = Kontakte.eigenesVeroeffentlichen(person, s.kontoId, ServerPersonen(verbindung, s.token))
        val kontakte = kontakteVon(s).alle().associateBy { it.kontoId }
        val eigene = ablage.eigeneOperationen(name, s.kontoId)
        return Freigaben(s.kontoId, s.geraetId, person, eigenes, ServerFreigaben(verbindung, s.token), eigene, kontakte::get, xwing = null)
    }

    private fun kontakt(s: GespeicherteSitzung, kontoId: String): Personenbuendel =
        kontakteVon(s).alle().firstOrNull { it.kontoId == kontoId }
            ?: throw Bedienfehler("Kein Kontakt $kontoId - zuerst \"kontakt-hinzufuegen\".")

    suspend fun freigabeAnlegen(kontoIds: List<String>) {
        val s = ablage.sitzung(name)
        val andere = kontoIds.map { kontakt(s, it) }
        val id = freigabenVon(s).anlegen(andere, Stufe.STUFE_KLASSISCH)
        println("Freigabe $id angelegt (klassisch) mit ${kontoIds.joinToString()}.")
    }

    suspend fun freigaben() {
        val s = ablage.sitzung(name)
        val alle = ServerFreigaben(verbindung, s.token).auflisten()
        if (alle.isEmpty()) return println("Noch keine Freigaben.")
        // Die Liste des Servers ist nicht geprüft; „freigabe <id>“ prüft das Log.
        for (f in alle) println("${f.freigabeId}  ${f.letzteNummer} Operationen  Mitglieder laut Server: ${f.mitglieder.joinToString()}")
    }

    suspend fun freigabe(id: String) {
        val s = ablage.sitzung(name)
        val f = freigabenVon(s).oeffnen(id, erwartet = null) // Die Mitglieder zeigt die Ausgabe.
        val v = f.verwaltung
        println("Freigabe $id: ${stufe(v.stufe)}, eigener Umschlag ${stufe(f.eigeneStufe)}")
        println("Mitglieder (aus dem signierten Log): ${v.mitglieder.joinToString()}")
        for (op in f.operationen) {
            val arten = op.inhalt.aenderungenList.joinToString { it.artCase.name.lowercase() }
            val geraet = op.inhalt.geraet.ifEmpty { "-" }.take(12)
            println("  ${op.nummer}  ${op.operationId}  von ${op.absender} Gerät $geraet (#${op.inhalt.nummer})  $arten")
        }
        // Nur Testinhalte (CLAUDE.md): Der Test-Client schreibt nie echte Daten.
        println("Inhalt (gemischt):")
        for ((pfad, w) in f.inhalt.felder.toSortedMap()) println("  $pfad = ${w.wert.toString(Charsets.UTF_8)}")
        for ((pfad, je) in f.inhalt.eigeneFelder.toSortedMap()) {
            for ((konto, w) in je.toSortedMap()) println("  $pfad ($konto) = ${w.wert.toString(Charsets.UTF_8)}")
        }
        for ((liste, elemente) in f.inhalt.listen.toSortedMap()) {
            for ((element, e) in elemente.toSortedMap()) println("  $liste[$element] = ${e.wert.toString(Charsets.UTF_8)}")
        }
        f.stoerung?.let {
            val ab = it.nummer?.let { n -> "ab Operation $n zählt nichts" } ?: "am Ende fehlt etwas"
            println("WARNUNG: Log gestört ($ab): ${it.grund}. Dieses Gerät schreibt nicht mehr in die Freigabe.")
        }
        for (h in v.herabstufungen) {
            println("Herabstufung ${h.operationId}: " + if (h.vollstaendig) "alle haben zugestimmt" else "es fehlen ${h.fehlt.joinToString()}")
        }
        if (v.klassischErlaubt && v.stufe == Stufe.STUFE_XWING) println("Hinweis: Die Freigabe ist herabgestuft, Umschläge auch ohne Post-Quanten-Schutz.")
        for (a in f.nichtLesbar) println("WARNUNG: Operation ${a.nummer} nicht lesbar: ${a.grund}")
        for (a in v.abgelehnt) println("WARNUNG: Operation ${a.nummer} abgelehnt: ${a.grund}")
    }

    suspend fun freigabeAufnehmen(id: String, kontoId: String) {
        val s = ablage.sitzung(name)
        val nummer = freigabenVon(s).aufnehmen(id, kontakt(s, kontoId))
        println("$kontoId in Freigabe $id aufgenommen (Operation $nummer).")
    }

    suspend fun freigabeFeld(id: String, pfad: String, text: String) {
        val s = ablage.sitzung(name)
        val aenderung = Aenderung.newBuilder()
            .setFeldGesetzt(FeldGesetzt.newBuilder().setPfad(pfad).setWert(ByteString.copyFromUtf8(text)))
            .build()
        println("Operation ${freigabenVon(s).aendern(id, listOf(aenderung), erwartet = null)} angehängt.")
    }

    /** Setzt ein Feld, das nur für dieses Konto gilt (E-B3e-1); leerer Text = zurückgenommen. */
    suspend fun freigabeEigenes(id: String, pfad: String, text: String) {
        val s = ablage.sitzung(name)
        val aenderung = Aenderung.newBuilder()
            .setEigenesFeldGesetzt(EigenesFeldGesetzt.newBuilder().setPfad(pfad).setWert(ByteString.copyFromUtf8(text)))
            .build()
        println("Operation ${freigabenVon(s).aendern(id, listOf(aenderung), erwartet = null)} angehängt.")
    }

    suspend fun freigabeElement(id: String, liste: String, element: String, text: String) {
        val s = ablage.sitzung(name)
        val aenderung = Aenderung.newBuilder()
            .setElementHinzugefuegt(ElementHinzugefuegt.newBuilder().setListe(liste).setElementId(element).setWert(ByteString.copyFromUtf8(text)))
            .build()
        println("Operation ${freigabenVon(s).aendern(id, listOf(aenderung), erwartet = null)} angehängt.")
    }

    suspend fun freigabeEntfernen(id: String, liste: String, element: String) {
        val s = ablage.sitzung(name)
        val freigaben = freigabenVon(s)
        val aenderung = freigaben.entfernen(freigaben.oeffnen(id, erwartet = null), liste, element)
        println("Operation ${freigaben.aendern(id, listOf(aenderung), erwartet = null)} angehängt.")
    }

    suspend fun freigabeHerabstufen(id: String) {
        val s = ablage.sitzung(name)
        val op = freigabenVon(s).herabstufen(id)
        println("Herabstufung $op beantragt; alle anderen Mitglieder müssen mit \"freigabe-zustimmen $id $op\" zustimmen.")
    }

    suspend fun freigabeZustimmen(id: String, herabstufung: String) {
        val s = ablage.sitzung(name)
        freigabenVon(s).zustimmen(id, herabstufung)
        println("Der Herabstufung $herabstufung zugestimmt.")
    }

    private fun stufe(s: Stufe) = if (s == Stufe.STUFE_XWING) "X-Wing" else "klassisch"

    fun schluessel() {
        val s = ablage.sitzung(name)
        val stand = ablage.schluessel(name, s.kontoId) ?: throw Bedienfehler("Auf diesem Gerät sind noch keine Schlüssel - zuerst anmelden.")
        println("Fingerabdruck: ${stand.bund.person.oeffentlich.fingerabdruck()}")
        println("Tresorschlüssel: ${stand.bund.tresor.versionen} Version(en)")
        if (stand.offenesBackup != null) println("Backup noch nicht hochgeladen - erneut anmelden.")
    }

    suspend fun sichern(datei: File) {
        if (!datei.isFile) throw Bedienfehler("$datei gibt es nicht")
        // Ohne hochgeladenes Schlüssel-Backup ginge die Sicherung mit dem Gerät verloren.
        val s = ablage.sitzung(name)
        if (ablage.schluessel(name, s.kontoId)?.offenesBackup != null) {
            throw Bedienfehler("Schlüssel-Backup noch nicht hochgeladen - zuerst erneut anmelden.")
        }
        val ergebnis = sicherungsablauf { kopf -> frage("Die Sicherung stammt von ${beschreibe(kopf)}. Überschreiben?") }
            .sichern(datei.readBytes(), SCHEMA_VERSION, automatisch = false) // von Hand: fragt bei fremder Sicherung
        when (ergebnis) {
            is Gesichert.Ja -> println("Gesichert: Zähler ${ergebnis.zaehler}, Version ${ergebnis.version}")
            is Gesichert.AnderesGeraet -> println("Nicht gesichert: Die Sicherung von ${beschreibe(ergebnis.kopf)} bleibt.")
            // Kommt nur beim automatischen Sichern vor, also nie hier.
            Gesichert.Ruht -> println("Nicht gesichert: automatisches Sichern ruht nach abgelehnter Übernahme.")
        }
    }

    suspend fun wiederherstellen(datei: File) {
        // Beim Wiederherstellen wird nichts hochgeladen, also auch nichts überschrieben.
        val ergebnis = sicherungsablauf { false }.wiederherstellen(
            SCHEMA_VERSION,
            bestaetigen = { sicherung -> frage("Sicherung von ${beschreibe(sicherung.kopf)} nach $datei schreiben?") },
            anwenden = { sicherung -> schreibeDatei(datei, sicherung.nutzlast) },
        )
        when (ergebnis) {
            is Wiederhergestellt.Ja -> println("Wiederhergestellt: Zähler ${ergebnis.kopf.zaehler} nach $datei")
            Wiederhergestellt.KeineSicherung -> println("Das Konto hat keine Datensicherung.")
            Wiederhergestellt.Abgelehnt -> println("Nichts geändert.")
        }
    }

    suspend fun fassungEinspielen(datei: File, version: Long) {
        // Wie wiederherstellen; der Zähler auf diesem Gerät sinkt dabei nicht (Sicherungsablauf).
        val ergebnis = sicherungsablauf { false }.fassungEinspielen(
            ServerSicherungsAblage(verbindung, ablage.sitzung(name).token),
            version,
            SCHEMA_VERSION,
            bestaetigen = { sicherung -> frage("Fassung $version von ${beschreibe(sicherung.kopf)} nach $datei schreiben?") },
            anwenden = { sicherung -> schreibeDatei(datei, sicherung.nutzlast) },
        )
        when (ergebnis) {
            is Wiederhergestellt.Ja -> println("Fassung $version eingespielt: Zähler ${ergebnis.kopf.zaehler} nach $datei")
            Wiederhergestellt.KeineSicherung -> println("Diese Fassung hat der Server nicht (mehr); siehe „fassungen“.")
            Wiederhergestellt.Abgelehnt -> println("Nichts geändert.")
        }
    }

    suspend fun fassungen() {
        val liste = ServerSicherungsAblage(verbindung, ablage.sitzung(name).token).fassungen()
        if (liste.isEmpty()) return println("Das Konto hat keine Datensicherung.")
        println("Fassungen auf dem Server, die neueste zuerst:")
        liste.forEach { println("  Version ${it.version}  ${ZEIT.format(it.gespeichert)}  ${it.bytes} Bytes") }
    }

    suspend fun sicherungLoeschen() {
        // Braucht keine Schlüssel; der gemerkte Zähler bleibt (siehe Sicherungsablauf.loeschen).
        val s = ablage.sitzung(name)
        Sicherungsablauf.loeschen(ServerSicherungsAblage(verbindung, s.token), ablage.sicherungsStand(name, s.kontoId))
        println("Datensicherung gelöscht (mit allen älteren Fassungen).")
    }

    suspend fun schluesselLoeschen() {
        val s = ablage.sitzung(name)
        ServerBackupAblage(verbindung, s.token).loeschen()
        println("Schlüssel-Backup gelöscht. Die Schlüssel auf diesem Gerät bleiben.")
    }

    suspend fun cloudLoeschen() {
        val s = ablage.sitzung(name)
        val andere = CloudLoeschen.alles(ServerKonto(verbindung, s.token))
        println("Beide Backups gelöscht, $andere andere Geräte und dieses Gerät gesperrt.")
    }

    suspend fun diagnoseSenden() {
        val s = ablage.sitzung(name)
        val groesse = try {
            Diagnose.senden(ServerDiagnoseAblage(verbindung, s.token), testDiagnose(Instant.now()))
        } catch (_: DiagnoseNichtFreigeschaltet) {
            // Konto-IDs sind Pseudonyme, keine Geheimnisse (CLAUDE.md).
            throw Bedienfehler(
                "Konto ${s.kontoId} hat keine Diagnose-Erlaubnis (in infra/werte.auto.tfvars bei diagnose_konten eintragen und tofu apply), " +
                    "oder dieses Gerät ist noch nicht freigeschaltet (von einem freigeschalteten Gerät aus freischalten).",
            )
        }
        println("Diagnose gesendet ($groesse Bytes).")
    }

    suspend fun kontoLoeschen() {
        val s = ablage.sitzung(name)
        if (!frage("Konto ${s.kontoId} mit Datensicherung, Schlüssel-Backup, Diagnosen und allen Geräten auf dem Server löschen?")) {
            return println("Nichts gelöscht.")
        }
        when (val ergebnis = KontoLoeschen.loeschen(ServerKontoLoeschen(verbindung, s.token, anmeldung())) { ablage.vergessen(name) }) {
            KontoLoeschung.Geloescht -> println("Konto gelöscht. Gerät \"$name\" ist vergessen; ein neues Anmelden legt ein neues Konto an.")
            is KontoLoeschung.Beantragt -> {
                println("Dieses Gerät ist nicht freigeschaltet: Löschung beantragt.")
                zeigeLoeschung(ergebnis.ab)
            }
        }
    }

    suspend fun kontoLoeschenAbbrechen() {
        ServerKontoLoeschen(verbindung, ablage.sitzung(name).token).abbrechen()
        println("Löschung abgebrochen (oder es war keine beantragt).")
    }

    private fun zeigeLoeschung(ab: Instant) =
        println("ACHTUNG: Das Konto wird ab ${ZEIT.format(ab)} gelöscht. Abbrechen mit \"konto-loeschen-abbrechen\" auf einem freigeschalteten Gerät.")

    /** Der Ablauf für das angemeldete Gerät; braucht Sitzung und eingerichtete Schlüssel. */
    private fun sicherungsablauf(uebernehmen: (Sicherungskopf) -> Boolean): Sicherungsablauf {
        val s = ablage.sitzung(name)
        val stand = ablage.schluessel(name, s.kontoId) ?: throw Bedienfehler("Auf diesem Gerät sind noch keine Schlüssel - zuerst anmelden.")
        return Sicherungsablauf(
            s.kontoId,
            s.geraetId,
            stand.bund.tresor,
            ServerSicherungsAblage(verbindung, s.token),
            ablage.sicherungsStand(name, s.kontoId),
            uebernehmen,
        )
    }

    private fun beschreibe(kopf: Sicherungskopf) =
        "Gerät ${kopf.geraetId} (Zähler ${kopf.zaehler}, ${kopf.erstellt}, Schema ${kopf.schemaVersion})"

    private fun frage(text: String): Boolean {
        print("$text \"ja\" eingeben: ")
        return readlnOrNull()?.trim()?.lowercase() == "ja"
    }
}

/**
 * Eine Diagnose wie aus der App, aber nur mit festen Werten (docs/formate.md):
 * Kopf und ein Ereignis, keine freien Zeichenketten.
 */
internal fun testDiagnose(jetzt: Instant): List<String> = listOf(
    """{"art":"kopf","format":"${Diagnose.FORMAT}","app":"testclient","variante":"testclient","android":0,"modell":"testclient","schema":$SCHEMA_VERSION,"anlass":"knopf"}""",
    """{"zeit":"${ZEIT.format(jetzt)}","stufe":"INFO","bereich":"testclient","ereignis":"diagnose_test"}""",
)

/**
 * RFC 3339 in UTC mit immer drei Nachkommastellen (docs/formate.md); abgeschnitten,
 * nicht gerundet. Instant.toString ließe bei genau .000 die Nachkommastellen weg.
 */
private val ZEIT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

/** Der Test-Client sichert Dateien unverändert; ihr Format ist Schema-Version 1. */
private const val SCHEMA_VERSION = 1

/** Schreibt erst in eine Nachbardatei und benennt dann um, damit nie eine halbe Datei entsteht. */
private fun schreibeDatei(datei: File, inhalt: ByteArray) {
    val ziel = datei.absoluteFile
    val tmp = File(ziel.parentFile, ziel.name + ".tmp")
    tmp.writeBytes(inhalt)
    Files.move(tmp.toPath(), ziel.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
