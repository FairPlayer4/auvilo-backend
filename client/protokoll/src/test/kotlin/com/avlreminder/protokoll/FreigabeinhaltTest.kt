package com.avlreminder.protokoll

import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.EigenesFeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.ElementEntfernt
import com.avlreminder.protokoll.inhalt.v1.ElementHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.protokoll.inhalt.v1.Uhr
import com.google.protobuf.ByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.random.Random

/** Mischen der Inhalte (S3, E-B3-7): Last-Writer-Wins je Feld, Listen als Mengen. */
class FreigabeinhaltTest {
    companion object {
        const val A = KONTO_ANNA
        const val B = KONTO_BEN

        /** Eine Operation [id] von [absender] zur Uhr [millis]/[zaehler]. */
        fun op(id: String, absender: String, millis: Long, zaehler: Int = 0, vararg aenderungen: Aenderung): GeleseneOperation {
            val inhalt = OperationInhalt.newBuilder().setOperationId(id).setFreigabeId(FREIGABE).setSchluesselVersion(1).setAbsender(absender)
                .setUhr(Uhr.newBuilder().setMillis(millis).setZaehler(zaehler)).addAllAenderungen(aenderungen.toList()).build()
            return GeleseneOperation(0, inhalt, ByteArray(32))
        }

        fun setze(pfad: String, wert: String): Aenderung =
            Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad(pfad).setWert(ByteString.copyFromUtf8(wert))).build()

        fun eigenes(pfad: String, wert: String): Aenderung =
            Aenderung.newBuilder().setEigenesFeldGesetzt(EigenesFeldGesetzt.newBuilder().setPfad(pfad).setWert(ByteString.copyFromUtf8(wert))).build()

        fun hinzu(element: String, wert: String, liste: String = "punkte"): Aenderung = Aenderung.newBuilder()
            .setElementHinzugefuegt(ElementHinzugefuegt.newBuilder().setListe(liste).setElementId(element).setWert(ByteString.copyFromUtf8(wert)))
            .build()

        fun weg(element: String, vararg gesehen: String, liste: String = "punkte"): Aenderung = Aenderung.newBuilder()
            .setElementEntfernt(ElementEntfernt.newBuilder().setListe(liste).setElementId(element).addAllHinzufuegungen(gesehen.toList()))
            .build()

        /** Was die App sieht, vergleichbar: Feldwerte und je Liste die Elemente mit Wert. */
        fun sicht(i: Freigabeinhalt): Pair<Map<String, String>, Map<String, Map<String, String>>> =
            i.felder.mapValues { it.value.wert.toString(Charsets.UTF_8) } to
                i.listen.mapValues { l -> l.value.mapValues { it.value.wert.toString(Charsets.UTF_8) } }

        fun eigene(i: Freigabeinhalt) = i.eigeneFelder.mapValues { p -> p.value.mapValues { it.value.wert.toString(Charsets.UTF_8) } }

        class Fall(
            private val name: String,
            val ops: List<GeleseneOperation>,
            val felder: Map<String, String> = emptyMap(),
            val punkte: Map<String, String> = emptyMap(),
            val eigene: Map<String, Map<String, String>> = emptyMap(),
        ) {
            override fun toString() = name
        }

        @JvmStatic
        fun faelle() = listOf(
            Fall("spätere Uhr gewinnt", listOf(op("1", B, 2_000, 0, setze("titel", "neu")), op("2", A, 1_000, 0, setze("titel", "alt"))), felder = mapOf("titel" to "neu")),
            Fall("bei gleicher Zeit gewinnt der höhere Zähler", listOf(op("1", B, 1_000, 2, setze("titel", "neu")), op("2", A, 1_000, 1, setze("titel", "alt"))), felder = mapOf("titel" to "neu")),
            // KRITISCH (E-B3e-1): Der Absender der Operation bestimmt, wessen Wert es ist.
            Fall("eigenes Feld: jede Person hat ihren Wert", listOf(op("1", A, 1_000, 0, eigenes("e", "Anna")), op("2", B, 2_000, 0, eigenes("e", "Ben"))), eigene = mapOf("e" to mapOf(A to "Anna", B to "Ben"))),
            Fall("eigenes Feld: der spätere Wert derselben Person gilt", listOf(op("1", A, 2_000, 0, eigenes("e", "")), op("2", A, 1_000, 0, eigenes("e", "alt"))), eigene = mapOf("e" to mapOf(A to ""))),
            Fall("eigenes und gemeinsames Feld mit gleichem Pfad sind getrennt", listOf(op("1", A, 1_000, 0, setze("e", "alle"), eigenes("e", "Anna"))), felder = mapOf("e" to "alle"), eigene = mapOf("e" to mapOf(A to "Anna"))),
            // S3: Gleichstand der Uhr entscheidet die Konto-ID, auf allen Geräten gleich.
            Fall("gleiche Uhr: die höhere Konto-ID gewinnt", listOf(op("1", B, 1_000, 0, setze("titel", "von Ben")), op("2", A, 1_000, 0, setze("titel", "von Anna"))), felder = mapOf("titel" to "von Ben")),
            Fall("in einer Operation gewinnt die letzte Änderung", listOf(op("1", A, 1_000, 0, setze("titel", "erst"), setze("titel", "dann"))), felder = mapOf("titel" to "dann")),
            Fall("Felder sind unabhängig", listOf(op("1", A, 2_000, 0, setze("titel", "T")), op("2", B, 1_000, 0, setze("notiz", "N"))), felder = mapOf("titel" to "T", "notiz" to "N")),
            Fall("Hinzufügen", listOf(op("1", A, 1_000, 0, hinzu("a", "gelb"))), punkte = mapOf("a" to "gelb")),
            Fall("Entfernen nimmt die gesehene Hinzufügung weg", listOf(op("1", A, 1_000, 0, hinzu("a", "gelb")), op("2", B, 2_000, 0, weg("a", "1")))),
            // E-B3-7: Entfernen gewinnt nur gegen Hinzufügen, die es gesehen hat.
            Fall(
                "Entfernen lässt eine ungesehene Hinzufügung stehen",
                listOf(op("1", A, 1_000, 0, hinzu("a", "alt")), op("2", B, 3_000, 0, weg("a", "1")), op("3", A, 2_000, 0, hinzu("a", "neu"))),
                punkte = mapOf("a" to "neu"),
            ),
            Fall("Entfernen vor dem Hinzufügen im Log wirkt trotzdem", listOf(op("2", B, 2_000, 0, weg("a", "1")), op("1", A, 1_000, 0, hinzu("a", "gelb")))),
            Fall("wieder hinzufügen nach dem Entfernen", listOf(op("1", A, 1_000, 0, hinzu("a", "alt")), op("2", B, 2_000, 0, weg("a", "1")), op("3", B, 3_000, 0, hinzu("a", "wieder"))), punkte = mapOf("a" to "wieder")),
            Fall("der Wert ist der der jüngsten Hinzufügung", listOf(op("1", A, 2_000, 0, hinzu("a", "jung")), op("2", B, 1_000, 0, hinzu("a", "alt"))), punkte = mapOf("a" to "jung")),
            Fall("Entfernen wirkt nur auf sein Element", listOf(op("1", A, 1_000, 0, hinzu("a", "A"), hinzu("b", "B")), op("2", B, 2_000, 0, weg("a", "1"))), punkte = mapOf("b" to "B")),
            Fall("Entfernen wirkt nur in seiner Liste", listOf(op("1", A, 1_000, 0, hinzu("a", "A"), hinzu("a", "X", liste = "andere")), op("2", B, 2_000, 0, weg("a", "1", liste = "andere"))), punkte = mapOf("a" to "A")),
            Fall("Entfernen ohne gesehene Hinzufügung wirkt nicht", listOf(op("1", A, 1_000, 0, hinzu("a", "gelb")), op("2", B, 2_000, 0, weg("a"))), punkte = mapOf("a" to "gelb")),
            Fall("Verwaltungsänderungen zählen nicht", listOf(op("1", A, 1_000, 0, FreigabeverwaltungTest.hinzu(B), FreigabeverwaltungTest.herab))),
        )

        /**
         * Zufällige Operationen mit wenigen Pfaden, Elementen und Uhren, damit sich
         * vieles überschneidet und gleiche Uhren oft vorkommen. Ein Entfernen nennt
         * eine zufällige Auswahl der bis dahin erzeugten Hinzufügungen.
         */
        fun zufaellig(r: Random): List<GeleseneOperation> {
            val hinzugefuegt = mutableListOf<Pair<String, String>>() // Element zu operation_id
            return (1..r.nextInt(5, 30)).map { n ->
                val id = "op$n"
                val aenderungen = (1..r.nextInt(1, 4)).map {
                    val element = "e${r.nextInt(3)}"
                    when (r.nextInt(4)) {
                        3 -> eigenes("g${r.nextInt(2)}", "w$n-$it")
                        0 -> setze("f${r.nextInt(3)}", "w$n-$it")
                        1 -> hinzu(element, "w$n-$it").also { hinzugefuegt += element to id }
                        else -> weg(element, *hinzugefuegt.filter { it.first == element && r.nextBoolean() }.map { it.second }.toTypedArray())
                    }
                }
                op(id, listOf(A, B, KONTO_CARL).random(r), r.nextLong(1, 4), r.nextInt(2), *aenderungen.toTypedArray())
            }
        }
    }

    @ParameterizedTest
    @MethodSource("faelle")
    fun `mischt`(fall: Fall) {
        val (felder, listen) = sicht(Freigabeinhalt.aus(fall.ops))
        assertEquals(fall.felder, felder)
        assertEquals(fall.punkte, listen["punkte"].orEmpty())
        assertEquals(fall.eigene, eigene(Freigabeinhalt.aus(fall.ops)))
    }

    // KRITISCH (E-B3-7): Dieselbe Menge an Operationen ergibt in jeder Reihenfolge
    // denselben Inhalt, auch bei gleichen Uhren.
    @ParameterizedTest
    @ValueSource(longs = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20])
    fun `jede Reihenfolge ergibt denselben Inhalt`(seed: Long) {
        val r = Random(seed)
        val ops = zufaellig(r)
        val erwartet = Freigabeinhalt.aus(ops)
        repeat(25) {
            val gemischt = Freigabeinhalt.aus(ops.shuffled(r))
            assertEquals(sicht(erwartet), sicht(gemischt))
            assertEquals(eigene(erwartet), eigene(gemischt))
            assertEquals(erwartet.listen.mapValues { l -> l.value.mapValues { it.value.hinzufuegungen } }, gemischt.listen.mapValues { l -> l.value.mapValues { it.value.hinzufuegungen } })
            assertEquals(erwartet.felder.mapValues { it.value.gesetzt }, gemischt.felder.mapValues { it.value.gesetzt })
        }
    }

    @Test
    fun `ein Entfernen nennt die Hinzufügungen, die im Inhalt stehen`() {
        val i = Freigabeinhalt.aus(listOf(op("1", A, 1_000, 0, hinzu("a", "x")), op("2", B, 1_000, 0, hinzu("a", "y")), op("3", A, 2_000, 0, weg("a", "1"))))
        assertEquals(setOf("2"), i.listen.getValue("punkte").getValue("a").hinzufuegungen)
    }
}
