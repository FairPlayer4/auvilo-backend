package com.avlreminder.protokoll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * `protokoll` bleibt ohne Netz, ohne Android und ohne Dateien (CLAUDE.md): Server und
 * lokale Ablage sind Schnittstellen, die `verbindung`, Test-Client und App ausfüllen.
 * Netz und Dateien gibt es auch in der JDK, ohne eine Abhängigkeit in Gradle; darum
 * nennt dieser Test, was erlaubt ist, statt was verboten ist.
 *
 * Wird er rot: Gehört der Code hinter eine Schnittstelle? Nur wenn nicht, die Liste
 * mit Begründung ergänzen.
 */
class ImportregelTest {
    private val erlaubt = listOf(
        "com.avlreminder.protokoll.",
        "com.avlreminder.schnittstelle.v1.", // nur signiert.proto, siehe ModulgrenzeTest
        "com.google.crypto.tink.",
        "com.google.protobuf.",
        "java.io.ByteArrayOutputStream", // im Speicher
        "java.security.",
        "java.time.",
        "java.util.Base64",
        "java.util.HexFormat",
        "java.util.zip.",
        "kotlin.",
    )

    private fun verboten(zeilen: List<String>): List<String> =
        zeilen.mapNotNull { Regex("""^import\s+(\S+)""").find(it)?.groupValues?.get(1) }.filter { i -> erlaubt.none(i::startsWith) }

    @Test
    fun `protokoll importiert nur Krypto, Formate und reine JDK-Teile`() {
        val quellen = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(quellen.isNotEmpty(), "keine Quellen gefunden in ${File("").absolutePath}")
        assertEquals(emptyList<String>(), quellen.flatMap { f -> verboten(f.readLines()).map { "${f.name}: $it" } })
    }

    @Test
    fun `Netz, Android, Dateien und Coroutinen-Bibliothek fallen auf`() {
        val falsch = listOf("java.net.URI", "java.io.File", "java.nio.file.Files", "android.util.Log", "okhttp3.OkHttpClient", "kotlinx.coroutines.delay")
        assertEquals(falsch, verboten(falsch.map { "import $it" } + "import java.time.Instant"))
    }
}
