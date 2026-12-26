package com.droid.smallstudio.domain.autoimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinCodeFormatterTest {

    @Test
    fun checkFormatting_detectsIndentationSpacingAndTrailingWhitespace_ignoresStrings() {
        val messy = """
            package com.droid.test


            @Composable
            fun App(){
            Column(modifier = Modifier. safeDrawingPadding()) {
            Text("Salut,la compagnie!{")   
            foo(1,2)
            }
            }
        """.trimIndent()

        val issues = KotlinCodeFormatter.checkFormatting("shared/src/commonMain/kotlin/App.kt", messy)
        assertTrue("Should detect redundant blank line", issues.any { it.message.contains("ligne vide") })
        assertTrue("Should detect missing space before '{'", issues.any { it.message.contains("avant '{'") })
        assertTrue("Should detect indentation issue", issues.any { it.message.contains("indentation") })
        assertTrue("Should detect space after '.'", issues.any { it.message.contains("après '.'") })
        assertTrue("Should detect trailing whitespace", issues.any { it.message.contains("fin de ligne") })
        assertTrue("Should detect missing space after ','", issues.any { it.message.contains("après ','") })
        // Must NOT flag the comma or '{' inside the string literal "Salut,la compagnie!{"
        val stringLineIssues = issues.filter { it.line == 7 }
        assertTrue(
            "Should only flag trailing spaces on string line, not comma/brace inside string",
            stringLineIssues.none { it.message.contains("avant '{'") || it.message.contains("après ','") }
        )
    }

    @Test
    fun formatKotlinCode_fixesAllIssuesAndIsIdempotent() {
        val messy = """
            package com.droid.test


            @Composable
            fun App(){
            Column(modifier = Modifier. safeDrawingPadding()) {
            Text("Salut,la compagnie!")   
            foo(1,2)
            }
            }
        """.trimIndent()

        val res1 = KotlinCodeFormatter.formatKotlinCode(messy)
        assertTrue("Should apply fixes", res1.fixesApplied > 0)
        assertTrue(res1.formattedCode.contains("fun App() {"))
        assertTrue(res1.formattedCode.contains("    Column(modifier = Modifier.safeDrawingPadding()) {"))
        assertTrue(res1.formattedCode.contains("        Text(\"Salut,la compagnie!\")"))
        assertTrue(res1.formattedCode.contains("        foo(1, 2)"))

        val remaining = KotlinCodeFormatter.checkFormatting("App.kt", res1.formattedCode)
        assertEquals("Formatted code should have 0 formatting warnings", 0, remaining.size)

        val res2 = KotlinCodeFormatter.formatKotlinCode(res1.formattedCode)
        assertEquals("Formatting must be idempotent", res1.formattedCode, res2.formattedCode)
        assertEquals(0, res2.fixesApplied)
    }
}
