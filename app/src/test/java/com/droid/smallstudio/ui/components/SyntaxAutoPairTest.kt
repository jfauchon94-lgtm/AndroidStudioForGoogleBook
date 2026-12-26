package com.droid.smallstudio.ui.components

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class SyntaxAutoPairTest {

    @Test
    fun applySyntaxAutoPair_insertsClosingDelimitersAndKeepsCursorInside() {
        val cases = listOf(
            "(" to "()",
            "[" to "[]",
            "{" to "{}",
            "\"" to "\"\""
        )
        for ((opener, expected) in cases) {
            val prev = TextFieldValue(text = "", selection = TextRange(0))
            val next = TextFieldValue(text = opener, selection = TextRange(1))
            val res = applySyntaxAutoPair(prev, next)
            assertEquals("Expected $expected for $opener", expected, res.text)
            assertEquals(1, res.selection.start)
            assertEquals(1, res.selection.end)
        }
    }

    @Test
    fun applySyntaxAutoPair_skipsOverExistingCloserAndIgnoresFrenchApostrophe() {
        // Skip over existing ')'
        val prevClose = TextFieldValue(text = "foo()", selection = TextRange(4))
        val nextClose = TextFieldValue(text = "foo())", selection = TextRange(5))
        val resClose = applySyntaxAutoPair(prevClose, nextClose)
        assertEquals("foo()", resClose.text)
        assertEquals(5, resClose.selection.start)

        // Do not auto-pair apostrophe inside "l'heure"
        val prevApo = TextFieldValue(text = "l", selection = TextRange(1))
        val nextApo = TextFieldValue(text = "l'", selection = TextRange(2))
        val resApo = applySyntaxAutoPair(prevApo, nextApo)
        assertEquals("l'", resApo.text)
        assertEquals(2, resApo.selection.start)
    }

    @Test
    fun applySyntaxAutoPair_backspaceRemovesEmptyPair() {
        val prev = TextFieldValue(text = "fun App()", selection = TextRange(8))
        val next = TextFieldValue(text = "fun App)", selection = TextRange(7))
        val res = applySyntaxAutoPair(prev, next)
        assertEquals("fun App", res.text)
        assertEquals(7, res.selection.start)
    }
}
