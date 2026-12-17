package com.carlink.core.connection

/**
 * The Android Auto engine's latest now-playing metadata, mirrored from the ":aa" process by
 * [AndroidAutoAdapter]. Only read by [ReglinkDisplay] in the main process.
 */
internal object ReglinkNowPlaying {
    @Volatile var aa: ReglinkMedia? = null

    fun setAa(title: String?, artist: String?, playing: Boolean) {
        aa = ReglinkMedia(
            title = title?.trim()?.takeIf { it.isNotEmpty() },
            artist = artist?.trim()?.takeIf { it.isNotEmpty() },
            playing = playing,
        )
    }

    fun clearAa() {
        aa = null
    }
}
