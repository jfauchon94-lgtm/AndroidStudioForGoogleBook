package com.droid.smallstudio.domain.autoimport

import com.droid.smallstudio.data.BuildDiagnostic
import com.droid.smallstudio.data.BuildSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinQuickFixEngineTest {

    @Test
    fun removesInternalAndUnresolvedImportsFromRealComposeMultiplatformErrors() {
        val brokenCode = """
            package com.droid.test

            import androidx.compose.foundation.layout.weight
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import io.ktor.client.HttpClient
            import junit.framework.TestCase
            import org.jetbrains.test.Helper

            @Composable
            fun App() {
                Text("Bonjour")
            }
        """.trimIndent()

        val diagnostics = listOf(
            BuildDiagnostic(
                severity = BuildSeverity.ERROR,
                file = "shared/src/commonMain/kotlin/com/droid/test/App.kt",
                line = 12,
                column = 10,
                message = "Cannot access 'val RowColumnParentData?.weight: Float': it is internal in file."
            ),
            BuildDiagnostic(
                severity = BuildSeverity.ERROR,
                file = "shared/src/commonMain/kotlin/com/droid/test/App.kt",
                line = 6,
                column = 8,
                message = "Unresolved reference 'io'."
            ),
            BuildDiagnostic(
                severity = BuildSeverity.ERROR,
                file = "shared/src/commonMain/kotlin/com/droid/test/App.kt",
                line = 7,
                column = 8,
                message = "Unresolved reference 'junit'."
            ),
            BuildDiagnostic(
                severity = BuildSeverity.ERROR,
                file = "shared/src/commonMain/kotlin/com/droid/test/App.kt",
                line = 8,
                column = 21,
                message = "Unresolved reference 'test'."
            )
        )

        val result = KotlinQuickFixEngine.applyQuickFixes(brokenCode, diagnostics)

        assertEquals(4, result.appliedFixesCount)
        assertFalse(result.fixedCode.contains("layout.weight"))
        assertFalse(result.fixedCode.contains("io.ktor"))
        assertFalse(result.fixedCode.contains("junit.framework"))
        assertFalse(result.fixedCode.contains("org.jetbrains.test"))
        assertTrue(result.fixedCode.contains("import androidx.compose.material3.Text"))
        assertTrue(result.fixedCode.contains("fun App()"))
    }

    @Test
    fun extractsFencedKotlinBlockFromGeminiMarkdownResponse() {
        val md = """
            Voici le fichier corrigé :
            ```kotlin
            package com.droid.test

            fun App() = Unit
            ```
        """.trimIndent()

        val extracted = KotlinQuickFixEngine.extractKotlinCodeFromMarkdown(md)
        assertEquals("package com.droid.test\n\nfun App() = Unit\n", extracted)
    }
}
