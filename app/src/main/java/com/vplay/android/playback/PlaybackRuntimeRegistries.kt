/*
 * 创建时间：2026-11-26 16:35:00
 *
 * 播放导航期全局注册表的统一清理入口：
 * 将 PlaybackPlaylistRegistry、RandomPlaybackQueueRegistry 与 PendingPlaybackOptions 收敛为一处清理，
 * 避免退出播放、登出、401 失效与切号时遗漏任一注册表导致旧账号/旧条目的播放上下文串味。
 *
 * 注意：PlaybackSessionRegistry 由 PlaybackService（正在播的会话）与 PlayerViewModel.onPlayerExit
 * （未起播的待消费条目）按生命周期精准回收，不在此一刀切清空。
 */

package com.vplay.android.playback

fun clearPlaybackNavigationRegistries() {
    PlaybackPlaylistRegistry.clear()
    RandomPlaybackQueueRegistry.clear()
    PendingPlaybackOptions.take()
}
