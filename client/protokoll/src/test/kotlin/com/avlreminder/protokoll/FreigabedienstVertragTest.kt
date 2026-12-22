package com.avlreminder.protokoll

import com.avlreminder.protokoll.attrappen.AnfrageUngueltig
import com.avlreminder.protokoll.attrappen.FreigabenImSpeicher
import com.avlreminder.protokoll.attrappen.SchonVergeben
import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.schnittstelle.v1.Umschlag
import com.avlreminder.schnittstelle.v1.UmschlagInhalt
import com.google.protobuf.ByteString
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * KRITISCH (E-B3e-9): Die Attrappe verhält sich wie der echte FreigabeDienst.
 * Dieselben Abläufe (proto/testvektoren/freigabendienst.json) spielt der Go-Test
 * `TestVertragFreigabedienst` gegen den Server. Weicht eine Seite ab, wird sie rot;
 * sonst bewiesen die Tests der App etwas über einen Server, den es nicht gibt.
 */
class FreigabedienstVertragTest {
    @Serializable
    data class Vertrag(val beschreibung: String, val ablaeufe: List<Ablauf>)

    @Serializable
    data class Ablauf(val name: String, val schritte: List<Schritt>) {
        override fun toString() = name
    }

    @Serializable
    data class Schritt(
        val konto: String,
        val aufruf: String,
        val freigabe: Int = 0,
        val mitglieder: List<String> = emptyList(),
        val operation: Int = 0,
        val inhalt: String = "",
        val groesse: Int? = null,
        val ab: Long = 0,
        val fehler: String? = null,
        val nummer: Long? = null,
        val log: List<String>? = null,
        val freigaben: List<String>? = null,
        val anzahl: Int? = null,
    )

    companion object {
        @JvmStatic
        fun ablaeufe() = Json.decodeFromString<Vertrag>(File(System.getProperty("testvektoren"), "freigabendienst.json").readText()).ablaeufe
    }

    private val server = FreigabenImSpeicher()

    private fun id(n: Int) = "%032x".format(n)

    private fun operation(s: Schritt) =
        NeueOperation(id(1000 + s.operation), s.groesse?.let(::ByteArray) ?: "operation-${s.operation}${s.inhalt}".toByteArray())

    private fun umschlag(s: Schritt, empfaenger: String): Umschlag = Umschlag.newBuilder().setInhalt(
        UmschlagInhalt.newBuilder().setFreigabeId(id(s.freigabe)).setSchluesselVersion(1).setEmpfaenger(empfaenger).setAbsender(s.konto)
            .setStufe(Stufe.STUFE_KLASSISCH).setChiffrat(ByteString.copyFromUtf8("chiffrat")).build().toByteString(),
    ).setSignatur(ByteString.copyFromUtf8("signatur")).build()

    /** Führt [s] aus und gibt das Ergebnis in der Form zurück, in der es im Vertrag steht. */
    private suspend fun ausfuehren(s: Schritt): Any? {
        val f = id(s.freigabe)
        val als = server.fuer(s.konto)
        return when (s.aufruf) {
            "anlegen" -> null.also { als.anlegen(f, s.mitglieder, s.mitglieder.map { umschlag(s, it) }, operation(s)) }
            "anhaengen" -> als.anhaengen(f, operation(s))
            "aufnehmen" -> als.mitgliedHinzufuegen(f, s.mitglieder.single(), umschlag(s, s.mitglieder.single()), operation(s))
            "holen" -> als.operationenHolen(f, s.ab).map { "${it.nummer} ${it.absender} ${it.operationId.toInt(16) - 1000}" }
            "auflisten" -> als.auflisten().map { "${it.freigabeId.toInt(16)} ${it.mitglieder.joinToString(",")} ${it.letzteNummer}" }
            "umschlaege" -> als.umschlaegeHolen(f).size
            "konto_loeschen" -> null.also { server.kontoLoeschen(s.konto) }
            else -> error("unbekannter Aufruf ${s.aufruf}")
        }
    }

    @ParameterizedTest
    @MethodSource("ablaeufe")
    fun `die Attrappe hält den Vertrag`(ablauf: Ablauf) = runBlocking {
        ablauf.schritte.forEachIndexed { i, s ->
            val (ergebnis, fehler) = try {
                ausfuehren(s) to null
            } catch (_: FreigabeNichtGefunden) {
                null to "nicht_gefunden"
            } catch (_: SchonVergeben) {
                null to "vergeben"
            } catch (_: AnfrageUngueltig) {
                null to "ungueltig"
            }
            val stelle = "Schritt ${i + 1}: $s"
            assertEquals(s.fehler, fehler, stelle)
            assertEquals(s.nummer ?: s.log ?: s.freigaben ?: s.anzahl, ergebnis, stelle)
        }
    }
}
