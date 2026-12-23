package com.avlreminder.protokoll

import com.avlreminder.protokoll.Logpruefung.Strom
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.google.protobuf.ByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.security.MessageDigest

/**
 * Lücken und getrennte Verläufe (B3-5, E-B3-6). Ehrliche Geräte schreiben einen
 * [Verlauf]; ein Server-Doppel lässt daraus weg, sortiert um, wiederholt oder
 * zeigt einen anderen Zweig. Die Prüfung muss jede dieser Sichten erkennen und
 * jede ehrliche annehmen.
 */
class LogpruefungTest {
    /**
     * Was ehrliche Geräte schreiben: Jede Operation kennt die ersten [kennt]
     * Operationen des Logs (Standard: alle bis dahin) und zählt je Gerät weiter.
     */
    class Verlauf(private val ops: MutableList<GeleseneOperation> = mutableListOf()) {
        private val zaehler = HashMap<Strom, Long>()

        fun schreibt(konto: String, geraet: String = "g1", kennt: Int = ops.size): Verlauf {
            val strom = Strom(konto, geraet)
            val nummer = (zaehler[strom] ?: 0) + 1
            zaehler[strom] = nummer
            val id = "op${ops.size + 1}-$konto-$geraet"
            val vorgaenger = if (kennt == 0) ByteArray(0) else ops[kennt - 1].hash
            val inhalt = OperationInhalt.newBuilder().setOperationId(id).setFreigabeId(FREIGABE).setSchluesselVersion(1)
                .setAbsender(konto).setGeraet(geraet).setNummer(nummer).setVorgaenger(ByteString.copyFrom(vorgaenger)).build()
            ops += GeleseneOperation(ops.size + 1L, inhalt, MessageDigest.getInstance("SHA-256").digest(id.toByteArray()))
            return this
        }

        /** Ein zweiter Zweig ab den ersten [n] Operationen (getrennter Verlauf). */
        fun zweig(n: Int) = Verlauf(ops.take(n).toMutableList()).also { z -> zaehler.forEach { (s, _) -> z.zaehler[s] = z.ops.count { Strom.von(it) == s }.toLong() } }

        val log: List<GeleseneOperation> get() = ops.toList()

        fun op(n: Int) = ops[n - 1]
    }

    /** Was der Server zeigt: [ops] in dieser Reihenfolge, fortlaufend nummeriert. */
    private companion object {
        const val A = KONTO_ANNA
        const val B = KONTO_BEN
        const val C = KONTO_CARL

        fun zeigt(vararg ops: GeleseneOperation) = ops.mapIndexed { i, op -> GeleseneOperation(i + 1L, op.inhalt, op.hash) }

        fun eigene(op: GeleseneOperation) = EigeneOperation(op.inhalt.nummer, op.operationId)

        /** Ehrlicher Verlauf: Anna legt an, Ben und Anna schreiben abwechselnd. */
        fun ehrlich() = Verlauf().schreibt(A).schreibt(B).schreibt(A).schreibt(B)

        @JvmStatic
        fun ehrlicheSichten() = listOf(
            Sicht("ehrlicher Verlauf", ehrlich().log),
            Sicht("gleichzeitig: zwei nennen denselben Vorgänger", Verlauf().schreibt(A).schreibt(A, kennt = 1).schreibt(B, kennt = 1).log),
            Sicht("zwei Geräte eines Kontos zählen getrennt", Verlauf().schreibt(A).schreibt(B, "g1").schreibt(B, "g2", kennt = 2).schreibt(B, "g1").log),
            Sicht("Operationen von vor B3c ohne Gerät", Verlauf().schreibt(A, "").schreibt(B, "").schreibt(A, "").log),
            Sicht("eigene Operation steht im Log", ehrlich().log, Strom(B, "g1"), eigene(ehrlich().op(4))),
            Sicht("eigene ältere Operation steht im Log", ehrlich().log, Strom(B, "g1"), eigene(ehrlich().op(2))),
            Sicht("nur die erste Operation", Verlauf().schreibt(A).log, Strom(A, "g1"), eigene(Verlauf().schreibt(A).op(1))),
        )

        @JvmStatic
        fun gestoerteSichten(): List<Sicht> {
            val v = ehrlich().schreibt(A).schreibt(B) // 6 Operationen: A B A B A B
            // Ben und Anna schreiben gleichzeitig; Bens zweite nennt Annas als Vorgänger, nicht seine erste.
            val g = Verlauf().schreibt(A).schreibt(B, kennt = 1).schreibt(A, kennt = 1).schreibt(B)
            // Getrennte Verläufe: Nach Op. 2 zeigt der Server Anna und Carl je einen eigenen Zweig.
            val gemeinsam = Verlauf().schreibt(A).schreibt(B)
            val zweigCarl = gemeinsam.zweig(2).schreibt(C).schreibt(B)
            val zweigAnna = gemeinsam.zweig(2).schreibt(A)
            return listOf(
                Sicht("lässt eine Operation in der Mitte weg", zeigt(v.op(1), v.op(2), v.op(4), v.op(5), v.op(6)), erwartet = 3, grund = "Vorgänger unbekannt"),
                Sicht("lässt eine Operation weg, die keiner als Vorgänger nennt", zeigt(g.op(1), g.op(3), g.op(4)), erwartet = 3, grund = "Lücke: Nummer 1 fehlt"),
                Sicht("lässt Bens erste Operation weg", zeigt(v.op(1), v.op(3)), erwartet = 2, grund = "Vorgänger unbekannt"),
                Sicht("vertauscht zwei Operationen", zeigt(v.op(1), v.op(3), v.op(2), v.op(4)), erwartet = 2, grund = "Vorgänger unbekannt"),
                Sicht("stellt eine Operation an den Anfang", zeigt(v.op(2), v.op(1)), erwartet = 1, grund = "Erste Operation nennt einen Vorgänger"),
                Sicht("wiederholt eine Operation", zeigt(v.op(1), v.op(2), v.op(2)), erwartet = 3, grund = "doppelt"),
                Sicht("zeigt Anna Bens Operation aus Carls Zweig", zeigt(zweigAnna.op(1), zweigAnna.op(2), zweigAnna.op(3), zweigCarl.op(4)), erwartet = 4, grund = "Vorgänger unbekannt"),
                Sicht(
                    "Ben nennt einen Vorgänger vor seiner eigenen vorigen Operation",
                    Verlauf().schreibt(A).schreibt(B).schreibt(A).schreibt(B, kennt = 1).log, erwartet = 4, grund = "kannte seine eigene vorige Operation nicht",
                ),
                Sicht("Operation ohne Vorgänger mitten im Log", Verlauf().schreibt(A).schreibt(B, kennt = 0).log, erwartet = 2, grund = "Vorgänger unbekannt"),
                Sicht("lässt Annas letzte eigene Operation weg", zeigt(v.op(1), v.op(2), v.op(3), v.op(4)), Strom(A, "g1"), eigene(v.op(5)), erwartet = null, grund = "fehlt im Log"),
                Sicht("eigene Operation von einem anderen Gerät", v.log, Strom(A, "g2"), eigene(v.op(5)), erwartet = null, grund = "fehlt im Log"),
            )
        }
    }

    class Sicht(
        private val name: String,
        val log: List<GeleseneOperation>,
        val strom: Strom = Strom(A, "g1"),
        val eigene: EigeneOperation? = null,
        val erwartet: Long? = null,
        val grund: String = "",
    ) {
        override fun toString() = name
    }

    @ParameterizedTest
    @MethodSource("ehrlicheSichten")
    fun `nimmt an`(s: Sicht) {
        assertNull(Logpruefung.pruefen(s.log, s.strom, s.eigene, gesehen = 0))
    }

    // KRITISCH (B3-5): Jede Manipulation des Servers fällt auf, an der ersten
    // Stelle, an der sie sich zeigt; davor zählt alles.
    @ParameterizedTest
    @MethodSource("gestoerteSichten")
    fun `erkennt`(s: Sicht) {
        val stoerung = Logpruefung.pruefen(s.log, s.strom, s.eigene, gesehen = 0)
        assertNotNull(stoerung)
        assertEquals(s.erwartet, stoerung!!.nummer)
        assertTrue(stoerung.grund.contains(s.grund), stoerung.grund)
    }
}
