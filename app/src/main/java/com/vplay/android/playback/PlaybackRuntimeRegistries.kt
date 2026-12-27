package com.vplay.android.playback

fun clearPlaybackNavigationRegistries() {
    PlaybackPlaylistRegistry.clear()
    RandomPlaybackQueueRegistry.clear()
    PendingPlaybackOptions.set(null)
}
