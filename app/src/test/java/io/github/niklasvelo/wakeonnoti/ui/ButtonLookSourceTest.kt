package io.github.niklasvelo.wakeonnoti.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Reads the sources (AutoAI task #1414): `ui/ButtonLook.kt` is the one place that draws the library's buttons, chips and
 * segmented buttons, with the look the app had before material3 1.5.0. A screen that imports the library's own, as an IDE
 * offers to, gets the pale one, and nothing else would say so. How they look is not tested here: that takes a screen
 * (CLAUDE.md, "Buttons and chips"). Gradle runs unit tests in the module directory.
 */
class ButtonLookSourceTest {
    private val sources = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val wrapped = listOf("Button", "OutlinedButton", "TextButton", "FilterChip", "AssistChip", "InputChip", "SegmentedButton")

    /** `ButtonDefaults` and `SegmentedButtonDefaults` are other names, and a wildcard would bring every one of them. */
    private val libraryOwn = Regex("""androidx\.compose\.material3\.(?:\*|(?:${wrapped.joinToString("|")})(?![A-Za-z0-9_]))""")

    @Test fun noOtherFileNamesTheLibrarysOwn() {
        assertTrue("no sources found", sources.size > 30)
        val named = sources.filter { it.name != HOME }.flatMap { file ->
            libraryOwn.findAll(file.readText()).map { "${file.name}: ${it.value}" }.toList()
        }
        assertEquals("use the one of ui/$HOME", emptyList<String>(), named)
    }

    @Test fun eachOneIsDeclaredInTheOnePlace() {
        val home = sources.single { it.name == HOME }.readText()
        for (name in wrapped) {
            assertTrue(name, Regex("""(?m)^internal fun (?:SingleChoiceSegmentedButtonRowScope\.)?$name\(""").containsMatchIn(home))
            assertTrue(name, home.contains("import androidx.compose.material3.$name as Library$name"))
        }
    }

    @Test fun theNamesAreToldApart() {
        assertTrue(libraryOwn.containsMatchIn("import androidx.compose.material3.OutlinedButton\n"))
        assertTrue(libraryOwn.containsMatchIn("androidx.compose.material3.FilterChip(selected = true)"))
        assertTrue(libraryOwn.containsMatchIn("import androidx.compose.material3.*"))
        assertTrue(libraryOwn.containsMatchIn("import androidx.compose.material3.Button\n"))
        assertTrue(libraryOwn.containsMatchIn("import androidx.compose.material3.TextButton\n"))
        assertTrue(libraryOwn.containsMatchIn("import androidx.compose.material3.SegmentedButton\n"))
        assertFalse(libraryOwn.containsMatchIn("import androidx.compose.material3.ButtonDefaults"))
        assertFalse(libraryOwn.containsMatchIn("import androidx.compose.material3.ButtonColors"))
        assertFalse(libraryOwn.containsMatchIn("import androidx.compose.material3.SegmentedButtonDefaults"))
        assertFalse(libraryOwn.containsMatchIn("import androidx.compose.material3.SingleChoiceSegmentedButtonRow"))
        assertFalse(libraryOwn.containsMatchIn("import androidx.compose.material3.InputChipDefaults"))
        assertFalse(libraryOwn.containsMatchIn("import androidx.compose.material3.OutlinedTextField"))
    }

    private companion object {
        const val HOME = "ButtonLook.kt"
    }
}
