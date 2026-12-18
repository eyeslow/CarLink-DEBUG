package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReglinkDisplayModelTest {
    private fun content(
        session: ReglinkSession? = null,
        hostVisible: Boolean = false,
        media: ReglinkMedia? = null,
        call: ReglinkCall? = null,
        now: Long = 10_000,
    ) = ReglinkDisplayModel.content(session, hostVisible, media, call, now)

    private fun text(session: ReglinkSession? = null, hostVisible: Boolean = false,
                     media: ReglinkMedia? = null, call: ReglinkCall? = null) =
        content(session, hostVisible, media, call) as ReglinkDisplayContent.Text

    private fun frameText(c: ReglinkDisplayContent, step: Int = 0) =
        String(ReglinkDisplayModel.frame(c, step), Charsets.US_ASCII)

    @Test fun hostVisibleAndNoSessionShowsCarLinkHome() {
        val c = text(hostVisible = true)
        assertEquals("CarLink Home", c.text)
        assertEquals(12, c.text.length)
        assertEquals("CarLink Home", frameText(c))
        assertEquals(1, ReglinkDisplayModel.frameCount(c))
    }

    @Test fun noHostAndNoSessionHidesTheDisplay() {
        assertEquals(ReglinkDisplayContent.Hidden, content())
    }

    @Test fun connectingShowsTheDeviceName() {
        val c = text(session = ReglinkSession(connected = false, deviceName = "Pixel 8"))
        assertEquals("Connecting with Pixel 8", c.text)
        assertEquals("Connecting w", frameText(c, 0))
        assertEquals("with Pixel 8", frameText(c, 14))
    }

    @Test fun connectedBannerWinsOverMedia() {
        val c = text(
            session = ReglinkSession(connected = true, deviceName = "Alice iPhone", banner = true),
            media = ReglinkMedia("Song", "Artist", playing = true),
        )
        assertEquals("Connected with Alice iPhone", c.text)
    }

    @Test fun connectedPlayingShowsTitleAndArtist() {
        val c = text(
            session = ReglinkSession(connected = true, deviceName = "Alice iPhone"),
            media = ReglinkMedia("Song", "Artist", playing = true),
        )
        assertEquals("Song - Artist", c.text)
        assertEquals("Song - Artis", frameText(c))
        assertEquals(13 + 4 + 3, ReglinkDisplayModel.frameCount(c))
    }

    @Test fun titleOnlyArtistOnlyAndMissingFields() {
        val s = ReglinkSession(connected = true, deviceName = "Phone")
        assertEquals("Only Title", text(session = s, media = ReglinkMedia("Only Title", null, true)).text)
        assertEquals("Only Artist", text(session = s, media = ReglinkMedia(null, "Only Artist", true)).text)
        assertEquals("Song - Artist", ReglinkDisplayModel.mediaLine(
            ReglinkMedia("  Song ", " Artist  ", true)))
        assertEquals("Phone", text(session = s, media = ReglinkMedia("Song", "Artist", playing = false)).text)
        assertEquals("Phone", text(session = s, media = ReglinkMedia("  ", " ", playing = true)).text)
        assertEquals("Phone", text(session = s, media = null).text)
    }

    @Test fun pausedOrNoMediaShowsDeviceNameNotCarPlay() {
        val c = text(
            session = ReglinkSession(connected = true, deviceName = "My Pixel"),
            media = ReglinkMedia("Song", "Artist", playing = false),
        )
        assertEquals("My Pixel", c.text)
        assertEquals("My Pixel    ", frameText(c))
    }

    @Test fun missingDeviceNameFallsBackToPhone() {
        val c = text(
            session = ReglinkSession(connected = true, deviceName = " "),
            media = ReglinkMedia("Song", "Artist", playing = false),
        )
        assertEquals("phone", c.text)
    }

    @Test fun incomingCallUsesFullWidthAndPrivateNumberFallback() {
        val c = text(call = ReglinkCall(ReglinkCallPhase.RINGING, "Alice"))
        assertEquals("Incoming call from Alice", c.text)
        assertEquals("Incoming cal", frameText(c, 0))
        val hidden = text(call = ReglinkCall(ReglinkCallPhase.RINGING, "  "))
        assertEquals("Incoming call from private number", hidden.text)
    }

    @Test fun dialingCallShowsCalling() {
        val c = text(call = ReglinkCall(ReglinkCallPhase.DIALING, "Bob"))
        assertEquals("Calling Bob", c.text)
    }

    @Test fun callOutranksConnectingAndMedia() {
        val c = text(
            session = ReglinkSession(connected = false, deviceName = "Phone"),
            media = ReglinkMedia("Song", "Artist", playing = true),
            call = ReglinkCall(ReglinkCallPhase.RINGING, "Alice"),
        )
        assertEquals("Incoming call from Alice", c.text)
        val active = content(
            session = ReglinkSession(connected = true, deviceName = "Phone"),
            media = ReglinkMedia("Song", "Artist", playing = true),
            call = ReglinkCall(ReglinkCallPhase.ACTIVE, "Alice", activeSinceMillis = 1_000),
        ) as ReglinkDisplayContent.Call
        assertEquals("Alice", active.contact)
        assertEquals("Alice |00:09", frameText(active))
    }

    @Test fun activeCallSplitsContactAndFixedDuration() {
        val c = content(call = ReglinkCall(ReglinkCallPhase.ACTIVE, "Alice", activeSinceMillis = 1_000)) as ReglinkDisplayContent.Call
        assertEquals("Alice", c.contact)
        assertEquals(9L, c.seconds)
        val frame = frameText(c, 0)
        assertEquals(12, frame.length)
        assertEquals("Alice |00:09", frame)
        assertEquals('|', frame[6])
        // A long contact scrolls only in the left six columns; the duration stays fixed on the right.
        val long = content(call = ReglinkCall(ReglinkCallPhase.ACTIVE, "John Smith", activeSinceMillis = 1_000)) as ReglinkDisplayContent.Call
        assertEquals("John S|00:09", frameText(long, 0))
        assertEquals("John S|00:09", frameText(long, 1))
        assertEquals("John S|00:09", frameText(long, 2))
        assertEquals("John S|00:09", frameText(long, 3))
        assertEquals("ohn Sm|00:09", frameText(long, 4))
        assertEquals(ReglinkDisplayModel.frameCount(long), 17)
        // Missing caller uses the private-number fallback and scrolls; duration stays put.
        val private = content(call = ReglinkCall(ReglinkCallPhase.ACTIVE, "", activeSinceMillis = 1_000)) as ReglinkDisplayContent.Call
        assertEquals("privat|00:09", frameText(private, 0))
    }

    @Test fun durationFormatting() {
        assertEquals("00:00", ReglinkDisplayModel.formatDuration(0))
        assertEquals("00:07", ReglinkDisplayModel.formatDuration(7))
        assertEquals("01:01", ReglinkDisplayModel.formatDuration(61))
        assertEquals("12:34", ReglinkDisplayModel.formatDuration(754))
        assertEquals("99:59", ReglinkDisplayModel.formatDuration(5_999))
        assertEquals("1h40m", ReglinkDisplayModel.formatDuration(6_000))
        assertEquals("60:00", ReglinkDisplayModel.formatDuration(3_600))
        assertEquals("10h0m", ReglinkDisplayModel.formatDuration(36_000))
    }

    @Test fun asciiTransliterationMatchesThePanel() {
        fun enc(s: String) = String(ReglinkDisplayModel.encodeAscii(s), Charsets.US_ASCII)
        assertEquals("AEOEUEaeoeuessSS", enc("ÄÖÜäöüßẞ"))
        assertEquals("Cafe", enc("Café"))
        assertEquals("??", enc("東京"))
        assertEquals("a/b", enc("a\\b"))
        assertEquals("a b", enc("a\nb"))
        assertEquals("Don't - go...", enc("Don’t – go…"))
        assertEquals(ReglinkDisplayModel.MAX_CELLS, ReglinkDisplayModel.encodeAscii("x".repeat(1_000)).size)
    }

    @Test fun marqueeScrollsAndWrapsThroughTheGap() {
        val c = ReglinkDisplayContent.Text("CARLINK 0123456789ABCDEFGHIJ")
        assertEquals("CARLINK 0123", frameText(c, 0))
        assertEquals("CARLINK 0123", frameText(c, 1))
        assertEquals("CARLINK 0123", frameText(c, 2))
        assertEquals("CARLINK 0123", frameText(c, 3))
        assertEquals("ARLINK 01234", frameText(c, 4))
        assertEquals(35, ReglinkDisplayModel.frameCount(c))
        assertEquals("    CARLINK ", frameText(c, 31))
        assertEquals("CARLINK 0123", frameText(c, 35))
    }

    @Test fun shortTextIsStaticAndLongTextIsCapped() {
        val home = ReglinkDisplayContent.Text("CarLink Home")
        assertTrue(ReglinkDisplayModel.frameCount(home) == 1)
        assertEquals(frameText(home, 0), frameText(home, 5))
        val huge = ReglinkDisplayContent.Text("x".repeat(600))
        assertEquals(512 + 4 + 3, ReglinkDisplayModel.frameCount(huge))
    }

    @Test fun payloadIsPaddedToTheStockFifteenBytes() {
        val frame = ReglinkDisplayModel.frame(ReglinkDisplayContent.Text("CarLink Home"), 0)
        val payload = ReglinkDisplayModel.payload(frame)
        assertEquals(15, payload.size)
        assertEquals("CarLink Home   ", String(payload, Charsets.US_ASCII))
        val space = ReglinkDisplayModel.payload(ByteArray(12) { 0x20 })
        assertEquals(15, space.size)
        assertTrue(space.all { it == 0x20.toByte() })
    }

    @Test fun connectedBannerLastsFiveSeconds() {
        assertEquals(5_000L, ReglinkDisplayModel.connectedBannerMillis())
        assertEquals(5_000L, ReglinkDisplayModel.CONNECTED_BANNER_MILLIS)
    }

    @Test fun carLinkUiInFrontShowsHomeOverAConnectedSession() {
        val c = text(
            session = ReglinkSession(connected = true, deviceName = "My Pixel"),
            hostVisible = true,
            media = ReglinkMedia("Song", "Artist", playing = true),
        )
        assertEquals("CarLink Home", c.text)
        val connecting = text(
            session = ReglinkSession(connected = false, deviceName = "My Pixel"),
            hostVisible = true,
        )
        assertEquals("Connecting with My Pixel", connecting.text)
        val banner = text(
            session = ReglinkSession(connected = true, deviceName = "My Pixel", banner = true),
            hostVisible = true,
        )
        assertEquals("Connected with My Pixel", banner.text)
    }

    @Test fun marqueeAndWriteCadenceIs300Millis() {
        assertEquals(300L, ReglinkDisplayModel.SPEED_MILLIS)
        assertEquals(3, ReglinkDisplayModel.START_HOLD_FRAMES)
        assertEquals(1200L, (ReglinkDisplayModel.START_HOLD_FRAMES + 1) * ReglinkDisplayModel.SPEED_MILLIS)
    }

    @Test fun hiddenContentHasNoFrames() {
        assertEquals(0, ReglinkDisplayModel.frameCount(ReglinkDisplayContent.Hidden))
        assertFalse(ReglinkDisplayModel.animationKey(ReglinkDisplayContent.Hidden).isNotEmpty())
    }
}
