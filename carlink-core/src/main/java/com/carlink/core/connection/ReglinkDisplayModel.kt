package com.carlink.core.connection

import java.text.Normalizer
import java.util.Locale

/** What the phone is playing, as far as the red display cares. */
internal data class ReglinkMedia(val title: String?, val artist: String?, val playing: Boolean)

internal enum class ReglinkCallPhase { RINGING, DIALING, ACTIVE }

/** A CarPlay call: phase, caller (name or number) and when the connected call began. */
internal data class ReglinkCall(
    val phase: ReglinkCallPhase,
    val caller: String,
    val activeSinceMillis: Long? = null,
)

/** The running projection session, for the display's text states. */
internal data class ReglinkSession(
    val connected: Boolean,
    val deviceName: String?,
    /** True while the "Connected with …" banner is still due. */
    val banner: Boolean = false,
)

/** What the red matrix shows in one frame. */
internal sealed interface ReglinkDisplayContent {
    data object Hidden : ReglinkDisplayContent

    /** Full 12-column marquee. */
    data class Text(val text: String) : ReglinkDisplayContent

    /** Left 6-column marquee, a separator, and the call duration fixed in the last 5 columns. */
    data class Call(val contact: String, val seconds: Long) : ReglinkDisplayContent
}

/**
 * Pure display logic for the Raise Mazda red matrix (12 columns, one byte per column, no UTF-8, no
 * hardware scrolling), proven on the car by ReglinkCanbusTester (docs/small-display-marquee.md).
 */
internal object ReglinkDisplayModel {
    const val WIDTH = 12
    const val CALL_LEFT_WIDTH = 6
    const val DURATION_WIDTH = 5
    const val GAP = 4
    const val SPEED_MILLIS = 300L
    /** Extra start frames shown before a scrolling marquee advances; 3 adds 900 ms to the first 300 ms. */
    const val START_HOLD_FRAMES = 3
    const val MAX_CELLS = 512
    const val HOME_TEXT = "CarLink Home"
    const val FALLBACK_DEVICE = "phone"
    const val FALLBACK_CALLER = "private number"

    private const val STOCK_PAYLOAD_BYTES = 15
    private val WHITESPACE = Regex("\\s+")
    private val MARKS = Regex("\\p{M}+")

    /** The content for a snapshot, in priority order: call, connecting, connected banner, media, device, home. */
    fun content(
        session: ReglinkSession?,
        hostVisible: Boolean,
        media: ReglinkMedia?,
        call: ReglinkCall?,
        nowMillis: Long,
    ): ReglinkDisplayContent {
        if (call != null) {
            val caller = normalize(call.caller) ?: FALLBACK_CALLER
            return when (call.phase) {
                ReglinkCallPhase.RINGING -> ReglinkDisplayContent.Text("Incoming call from $caller")
                ReglinkCallPhase.DIALING -> ReglinkDisplayContent.Text("Calling $caller")
                ReglinkCallPhase.ACTIVE -> ReglinkDisplayContent.Call(
                    contact = caller,
                    seconds = call.activeSinceMillis?.let { ((nowMillis - it) / 1000L).coerceAtLeast(0L) } ?: 0L,
                )
            }
        }
        if (session != null) {
            val name = normalize(session.deviceName) ?: FALLBACK_DEVICE
            if (!session.connected) return ReglinkDisplayContent.Text("Connecting with $name")
            if (session.banner) return ReglinkDisplayContent.Text("Connected with $name")
            // CarLink's own screen in front (e.g. Mode → CarLink Home over a paused session).
            if (hostVisible) return ReglinkDisplayContent.Text(HOME_TEXT)
            val mediaLine = mediaLine(media)
            if (mediaLine != null) return ReglinkDisplayContent.Text(mediaLine)
            return ReglinkDisplayContent.Text(name)
        }
        if (hostVisible) return ReglinkDisplayContent.Text(HOME_TEXT)
        return ReglinkDisplayContent.Hidden
    }

    /** `Title - Artist`, only Title, only Artist; null when not playing or nothing to show. */
    fun mediaLine(media: ReglinkMedia?): String? {
        if (media == null || !media.playing) return null
        val title = normalize(media.title)
        val artist = normalize(media.artist)
        return when {
            title != null && artist != null -> "$title - $artist"
            title != null -> title
            artist != null -> artist
            else -> null
        }
    }

    /**
     * Turns text into the panel's single-byte cells: ASCII with German transliteration
     * (Ä→AE, Ö→OE, Ü→UE, ä→ae, ö→oe, ü→ue, ß→ss, ẞ→SS), other Latin accents stripped, unknown glyphs as `?`.
     * Control characters become spaces; `\` becomes `/` because the panel shows it as ¥.
     */
    fun encodeAscii(text: String): ByteArray {
        val out = StringBuilder(minOf(text.length, MAX_CELLS))
        var i = 0
        while (i < text.length && out.length < MAX_CELLS) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == ' '.code -> out.append(' ')
                Character.isWhitespace(cp) || Character.isISOControl(cp) -> out.append(' ')
                cp == '\\'.code -> out.append('/')
                cp in 0x20..0x7E -> out.append(cp.toChar())
                else -> appendTransliterated(out, cp)
            }
        }
        val size = minOf(out.length, MAX_CELLS)
        val bytes = ByteArray(size)
        for (j in 0 until size) bytes[j] = out[j].code.toByte()
        return bytes
    }

    private fun appendTransliterated(out: StringBuilder, cp: Int) {
        when (cp) {
            0xC4 -> { out.append("AE"); return }
            0xD6 -> { out.append("OE"); return }
            0xDC -> { out.append("UE"); return }
            0xE4 -> { out.append("ae"); return }
            0xF6 -> { out.append("oe"); return }
            0xFC -> { out.append("ue"); return }
            0xDF -> { out.append("ss"); return }
            0x1E9E -> { out.append("SS"); return }
            0xC6 -> { out.append("AE"); return }
            0xE6 -> { out.append("ae"); return }
            0xD8 -> { out.append("O"); return }
            0xF8 -> { out.append("o"); return }
            0xC5 -> { out.append("A"); return }
            0xE5 -> { out.append("a"); return }
            0x152 -> { out.append("OE"); return }
            0x153 -> { out.append("oe"); return }
            0x2018, 0x2019 -> { out.append('\''); return }
            0x201C, 0x201D -> { out.append('"'); return }
            0x2013, 0x2014 -> { out.append('-'); return }
            0x2026 -> { out.append("..."); return }
        }
        val single = String(Character.toChars(cp))
        val stripped = Normalizer.normalize(single, Normalizer.Form.NFD).replace(MARKS, "")
        val ascii = StringBuilder()
        for (c in stripped) if (c.code in 0x20..0x7E) ascii.append(c)
        if (ascii.isEmpty()) out.append('?') else out.append(ascii)
    }

    /** Number of distinct frames before the marquee repeats. */
    fun frameCount(content: ReglinkDisplayContent): Int = when (content) {
        ReglinkDisplayContent.Hidden -> 0
        is ReglinkDisplayContent.Text -> marquee(content.text, WIDTH).frameCount
        is ReglinkDisplayContent.Call -> marquee(content.contact, CALL_LEFT_WIDTH).frameCount
    }

    /** A frame of exactly 12 bytes for [step]. */
    fun frame(content: ReglinkDisplayContent, step: Int): ByteArray = when (content) {
        ReglinkDisplayContent.Hidden -> ByteArray(WIDTH) { 0x20 }
        is ReglinkDisplayContent.Text -> marquee(content.text, WIDTH).frame(step)
        is ReglinkDisplayContent.Call -> {
            val left = marquee(content.contact.ifBlank { FALLBACK_CALLER }, CALL_LEFT_WIDTH).frame(step)
            val right = formatDuration(content.seconds).padStart(DURATION_WIDTH).take(DURATION_WIDTH)
                .toByteArray(Charsets.US_ASCII)
            val out = ByteArray(WIDTH) { 0x20 }
            left.copyInto(out, 0, 0, CALL_LEFT_WIDTH)
            out[CALL_LEFT_WIDTH] = '|'.code.toByte()
            right.copyInto(out, CALL_LEFT_WIDTH + 1, 0, DURATION_WIDTH)
            out
        }
    }

    /** Resets the marquee when the animated text changes; a duration tick does not reset it. */
    fun animationKey(content: ReglinkDisplayContent): String = when (content) {
        ReglinkDisplayContent.Hidden -> ""
        is ReglinkDisplayContent.Text -> "T:${content.text}"
        is ReglinkDisplayContent.Call -> "C:${content.contact}"
    }

    /** Pads a window to the stock 15-byte Raise 0x07 payload with spaces. */
    fun payload(frame: ByteArray): ByteArray {
        val out = ByteArray(STOCK_PAYLOAD_BYTES) { 0x20 }
        frame.copyInto(out, 0, 0, minOf(frame.size, STOCK_PAYLOAD_BYTES))
        return out
    }

    /** How long the "Connected with …" banner stays before media or the device name returns. */
    fun connectedBannerMillis(): Long = CONNECTED_BANNER_MILLIS
    const val CONNECTED_BANNER_MILLIS = 5_000L

    /** `MM:SS` below 100 minutes (5 columns), `HhMMm` from there on (5 columns). */
    fun formatDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val minutes = s / 60L
        if (minutes < 100L) {
            return String.format(Locale.US, "%02d:%02d", minutes, s % 60L)
        }
        val hours = s / 3600L
        val mins = (s % 3600L) / 60L
        return when {
            hours >= 100L -> String.format(Locale.US, "%dh", hours).take(DURATION_WIDTH)
            hours < 10L -> String.format(Locale.US, "%dh%02dm", hours, mins)
            else -> String.format(Locale.US, "%dh%dm", hours, mins)
        }
    }

    private fun marquee(text: String, width: Int): ReglinkMarquee = ReglinkMarquee(encodeAscii(text), width, GAP)

    private fun normalize(text: String?): String? {
        if (text == null) return null
        return text.replace(WHITESPACE, " ").trim().takeIf { it.isNotEmpty() }
    }
}

/** Slides a fixed-width window over single-byte cells, with a gap of spaces between repetitions. */
internal class ReglinkMarquee(
    cells: ByteArray,
    val width: Int,
    val gap: Int = ReglinkDisplayModel.GAP,
) {
    private val cells: ByteArray = if (cells.size > ReglinkDisplayModel.MAX_CELLS) {
        cells.copyOf(ReglinkDisplayModel.MAX_CELLS)
    } else {
        cells
    }

    val isStatic: Boolean get() = cells.size <= width

    val frameCount: Int
        get() = when {
            cells.isEmpty() -> 1
            cells.size <= width -> 1
            else -> cells.size + gap + ReglinkDisplayModel.START_HOLD_FRAMES
        }

    /** Always exactly [width] bytes, padded with spaces; [step] may be any integer. */
    fun frame(step: Int): ByteArray {
        val out = ByteArray(width) { 0x20 }
        if (cells.isEmpty()) return out
        if (cells.size <= width) {
            cells.copyInto(out, 0, 0, cells.size)
            return out
        }
        val total = cells.size + gap
        val hold = ReglinkDisplayModel.START_HOLD_FRAMES
        val phase = Math.floorMod(step, total + hold)
        val offset = if (phase <= hold) 0 else phase - hold
        for (i in 0 until width) {
            val index = Math.floorMod(offset + i, total)
            out[i] = if (index < cells.size) cells[index] else 0x20
        }
        return out
    }
}
