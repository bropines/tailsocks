package io.github.bropines.tailscaled.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class SharePasteTest {
    @Test fun insertAtCaret() {
        val result = TextFieldValue("один три", TextRange(5)).pasteSelection("два ")
        assertEquals("один два три", result.text)
        assertEquals(TextRange(9), result.selection)
    }

    @Test fun replaceReversedSelectionAndKeepSurroundingText() {
        val result = TextFieldValue("https://old.org", TextRange(11, 8)).pasteSelection("example")
        assertEquals("https://example.org", result.text)
        assertEquals(TextRange(15), result.selection)
    }
}
