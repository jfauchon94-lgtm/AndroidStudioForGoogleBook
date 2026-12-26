package com.droid.smallstudio.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class CodeEditorTalkBackAccessibilityTest {

    @Test
    fun computeCursorLineInfo_tracksExactLineAndContentAcrossEdits() {
        val sample = """
            package com.droid.test

            @Composable
            fun App() {
                Text("Bonjour")
            }
        """.trimIndent()

        // Line 1: package com.droid.test
        val l1 = computeCursorLineInfo(sample, 0)
        assertEquals(1, l1.lineNumber)
        assertEquals("package com.droid.test", l1.lineText)

        // Line 2: empty line
        val line2Offset = sample.indexOf('\n') + 1
        val l2 = computeCursorLineInfo(sample, line2Offset)
        assertEquals(2, l2.lineNumber)
        assertEquals("", l2.lineText)

        // Line 5: Text("Bonjour")
        val textOffset = sample.indexOf("Text(\"Bonjour\")") + 4
        val l5 = computeCursorLineInfo(sample, textOffset)
        assertEquals(5, l5.lineNumber)
        assertEquals("    Text(\"Bonjour\")", l5.lineText)
    }
}
