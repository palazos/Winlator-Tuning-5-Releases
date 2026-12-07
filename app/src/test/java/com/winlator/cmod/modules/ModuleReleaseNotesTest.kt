package com.winlator.cmod.modules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModuleReleaseNotesTest {
    @Test
    fun tagComesFromTheReleasePage() {
        assertEquals("v0.1.11", releaseTag("https://github.com/palazos/tuning-mod-fg-tuning/releases/tag/v0.1.11"))
        assertNull(releaseTag("https://github.com/palazos/tuning-mod-fg-tuning/releases/latest"))
    }

    @Test
    fun notesKeepParagraphsAndListItems() {
        val html = """
            <div data-test-selector="body-content" class="markdown-body">
            <p>Low and Medium catch a smaller miss.</p>
            <ul><li>First</li><li>Second &amp; third</li></ul>
            </div>
        """.trimIndent()
        assertEquals(
            "Low and Medium catch a smaller miss.\n\n• First\n• Second & third",
            releaseNotesText(html),
        )
    }

    @Test
    fun missingBodyIsEmpty() {
        assertEquals("", releaseNotesText("<html></html>"))
    }
}
