package com.mochyy.mochymusic.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class AnimatedRemotePopupTextTest {

    @Test
    fun duplicateTitleAndBody_showsTextOnceAsHeadline() {
        val result = resolveRemotePopupText(
            rawTitle = "  Welcome to ASL Beats!  ",
            rawBody = "welcome to asl beats!",
            fallbackHeadline = "Notice",
        )
        assertEquals("Welcome to ASL Beats!", result.headline)
        assertEquals("", result.body)
    }

    @Test
    fun leadingThanksYou_isCorrectedAndDeduplicated() {
        val result = resolveRemotePopupText(
            rawTitle = "Thanks you for using our app",
            rawBody = "thanks you for using our app",
            fallbackHeadline = "Notice",
        )
        assertEquals("Thank you for using our app", result.headline)
        assertEquals("", result.body)
    }

    @Test
    fun leadingThanksYou_preservesCasingAndDoesNotRewriteOtherText() {
        assertEquals("Thank you!", normalizeLeadingThankYou("Thanks you!"))
        assertEquals("thank you for listening", normalizeLeadingThankYou("thanks you for listening"))
        assertEquals("THANK YOU ALL", normalizeLeadingThankYou("THANKS YOU ALL"))
        assertEquals(
            "Please note: thanks you for patience",
            normalizeLeadingThankYou("Please note: thanks you for patience"),
        )
        assertEquals(
            "Keep enjoying new playlists.",
            normalizeLeadingThankYou("Keep enjoying new playlists."),
        )
        assertEquals(
            "Thanks your friend for sharing",
            normalizeLeadingThankYou("Thanks your friend for sharing"),
        )
    }

    @Test
    fun blankTitle_usesExpectedFallbackHeadlines() {
        val notice = resolveRemotePopupText("", "Server maintenance finished.", "Notice")
        assertEquals("Notice", notice.headline)
        assertEquals("Server maintenance finished.", notice.body)

        val warning = resolveRemotePopupText("   ", "Please update your profile.", "Warning")
        assertEquals("Warning", warning.headline)
        assertEquals("Please update your profile.", warning.body)

        val announcement = resolveRemotePopupText("", "New festival playlist is live!", "Announcement")
        assertEquals("Announcement", announcement.headline)
        assertEquals("New festival playlist is live!", announcement.body)
    }

    @Test
    fun distinctTitleAndBody_areBothPreserved() {
        val result = resolveRemotePopupText(
            rawTitle = "Big Update",
            rawBody = "Thanks you for waiting — enjoy smoother playback.",
            fallbackHeadline = "Announcement",
        )
        assertEquals("Big Update", result.headline)
        assertEquals("Thank you for waiting — enjoy smoother playback.", result.body)
    }

    @Test
    fun bothBlank_returnsFallbackHeadlineAndEmptyBody() {
        val result = resolveRemotePopupText("  ", "", "Announcement")
        assertEquals("Announcement", result.headline)
        assertEquals("", result.body)
    }
}
