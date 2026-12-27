/*
 * 播放器纯逻辑测试：继续播放位置（进 Media3 前用明确起播位置，不依赖固定延迟 seek）、
 * 播放失败的类别映射（用户只看类别那一句人话，技术串只进可复制的 detail，且绝不带播放 URL/api_key）。
 */

package com.vplay.android.ui.player

import com.vplay.android.R
import com.vplay.android.core.network.EmbyHttpException
import com.vplay.android.playerOrientationForFullscreen
import android.content.pm.ActivityInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerScreenResumeTest {
    @Test
    fun background_pausesBufferingWithPlayIntent_butLeavesManualPauseAndEndedAlone() {
        fun shouldPause(state: Int, play: Boolean): Boolean {
            val player = java.lang.reflect.Proxy.newProxyInstance(
                Player::class.java.classLoader, arrayOf(Player::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getPlaybackState" -> state
                    "getPlayWhenReady" -> play
                    "isPlaying" -> state == Player.STATE_READY && play
                    else -> null
                }
            } as Player
            return shouldPauseOnBackground(player)
        }
        assertTrue(shouldPause(Player.STATE_BUFFERING, true))
        assertTrue(shouldPause(Player.STATE_READY, true))
        assertFalse(shouldPause(Player.STATE_BUFFERING, false))
        assertFalse(shouldPause(Player.STATE_READY, false))
        assertFalse(shouldPause(Player.STATE_ENDED, true))
    }

    @Test
    fun resolveResumeStartPositionMs_withPositiveTicks_returnsMilliseconds() {
        assertEquals(50000L, resolveResumeStartPositionMs(500000000L))
    }

    @Test
    fun resolveResumeStartPositionMs_withNullOrZero_returnsNull() {
        assertNull(resolveResumeStartPositionMs(null))
        assertNull(resolveResumeStartPositionMs(0L))
    }

    @Test
    fun playbackErrorOf_httpStatus_mapsToServerKindAndKeepsPathInDetail() {
        val error = playbackErrorOf(
            itemId = "item-1",
            error = EmbyHttpException("Items/item-1/PlaybackInfo", 500),
        )

        // 用户可见的只有类别那一句（资源），HTTP 路径与状态码留在可复制的 detail 里
        assertEquals(PlayerFailureKind.Server, error.kind)
        assertEquals(R.string.player_error_server, error.kind.messageRes)
        assertTrue(error.detail.contains("status=500"))
        assertTrue(error.detail.contains("path=Items/item-1/PlaybackInfo"))
    }

    @Test
    fun playbackFailureLogMessage_usesGenericTechnicalContext() {
        val message = playbackFailureLogMessage(
            itemId = "item-1",
            error = EmbyHttpException("Items/item-1/PlaybackInfo", 500, "Server Error"),
        )

        assertEquals(
            "PlaybackInfo rejected: itemId=item-1, status=500, path=Items/item-1/PlaybackInfo, bodySummary=Server Error",
            message,
        )
    }

    /** R3：release 下只有错误码名能区分解码器失败/解析失败/TLS，日志必须带上它。 */
    @Test
    fun playbackFailureLogMessage_playbackException_appendsErrorCodeName() {
        val message = playbackFailureLogMessage(
            itemId = "item-1",
            error = playbackException(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED),
        )

        assertEquals(
            "Failed to load playback session: itemId=item-1, error=PlaybackException, " +
                "code=ERROR_CODE_DECODER_INIT_FAILED",
            message,
        )
    }

    /** R3：起播失败走 playbackErrorOf，PlaybackException 也要给出错误码；kind 与 PlayerScreen 同一套映射。 */
    @Test
    fun playbackErrorOf_playbackException_keepsErrorCodeAndKind() {
        val error = playbackErrorOf(
            itemId = "item-1",
            error = playbackException(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED),
        )

        assertEquals(PlayerFailureKind.Decoder, error.kind)
        assertTrue(error.detail, error.detail.contains("code=ERROR_CODE_DECODER_INIT_FAILED"))
        assertFalse(error.detail, error.detail.contains("api_key"))
    }

    @Test
    fun isEmbeddedBilingualSubtitleLabel_onlyMatchesChineseJapaneseBitmapLabels() {
        assertEquals(true, isEmbeddedBilingualSubtitleLabel("chs&jpn"))
        assertEquals(true, isEmbeddedBilingualSubtitleLabel("cht&jpn (zh)"))
        assertEquals(false, isEmbeddedBilingualSubtitleLabel("Chinese (ASS)"))
        assertEquals(false, isEmbeddedBilingualSubtitleLabel("jpn"))
    }

    @Test
    fun isTrackSnapshotReady_doesNotTreatEmptyControllerSnapshotAsReady() {
        assertFalse(isTrackSnapshotReady(Tracks.EMPTY))
    }

    @Test
    fun isTrackSnapshotReady_waitsForTextTrackAfterVideoAudioSnapshot() {
        val videoFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .build()
        val videoGroup = Tracks.Group(
            TrackGroup(videoFormat),
            /* adaptiveSupported= */ true,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(true),
        )

        assertFalse(isTrackSnapshotReady(Tracks(listOf(videoGroup))))
    }

    @Test
    fun playbackErrorOf_unexpectedError_mapsToUnknownKind() {
        val error = playbackErrorOf(
            itemId = "item-1",
            error = IllegalStateException("HTTP request failed: Items/item-1/PlaybackInfo"),
        )

        assertEquals(PlayerFailureKind.Unknown, error.kind)
        assertEquals(true, error.kind.recoverable)
    }

    @Test
    fun playerPlaybackErrorOf_mapsMedia3CodesToKinds() {
        assertEquals(
            PlayerFailureKind.Network,
            playerPlaybackErrorOf(playbackException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED), "i")
                .kind,
        )
        assertEquals(
            PlayerFailureKind.Server,
            playerPlaybackErrorOf(playbackException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS), "i").kind,
        )
        assertEquals(
            PlayerFailureKind.Decoder,
            playerPlaybackErrorOf(playbackException(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED), "i").kind,
        )
        // 格式/能力/DRM 层面放不了：与"视频轨没被选中"同类，不给重试
        assertEquals(
            false,
            playerPlaybackErrorOf(
                playbackException(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED),
                "i",
            ).kind.recoverable,
        )
        assertEquals(
            PlayerFailureKind.Unknown,
            playerPlaybackErrorOf(playbackException(PlaybackException.ERROR_CODE_UNSPECIFIED), "i").kind,
        )
    }

    /**
     * 播放异常的 message 常带完整播放 URL（含 api_key），而 `detail` 显示在详情弹层并被
     * 用户一键复制外发，是比 logcat 更往外的渠道，所以两者都不能带 message。
     */
    @Test
    fun playerPlaybackErrorOf_neverCarriesExceptionMessageIntoDetail() {
        val leaky = PlaybackException(
            "HTTP error 403 on http://192.0.2.10:8096/videos/stream?api_key=SECRET",
            IOException("connect failed"),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )

        val detail = playerPlaybackErrorOf(leaky, itemId = "item-1").detail

        assertFalse(detail, detail.contains("api_key"))
        assertFalse(detail, detail.contains("192.0.2.10"))
        assertTrue(detail, detail.contains("itemId=item-1"))
        assertTrue(detail, detail.contains("IOException"))
    }

    private fun playbackException(errorCode: Int): PlaybackException =
        PlaybackException("playback failed", IOException("underlying"), errorCode)

    @Test
    fun playerOrientationForFullscreen_returnsPortraitOutsideFullscreen() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            playerOrientationForFullscreen(landscapeFullscreen = false),
        )
    }

    @Test
    fun playerOrientationForFullscreen_returnsFixedLandscapeInFullscreen() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            playerOrientationForFullscreen(landscapeFullscreen = true),
        )
    }

    @Test
    fun resolvePlaybackToggleAction_handlesIdleEmptyAndErrorStates() {
        assertEquals(
            PlaybackToggleAction.REPLAY_FROM_START,
            resolvePlaybackToggleAction(
                playbackState = Player.STATE_ENDED,
                hasCurrentMediaItem = true,
                hasActivePlaybackSession = true,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackToggleAction.RECOVER_MEDIA,
            resolvePlaybackToggleAction(
                playbackState = Player.STATE_IDLE,
                hasCurrentMediaItem = false,
                hasActivePlaybackSession = false,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackToggleAction.PREPARE_AND_PLAY,
            resolvePlaybackToggleAction(
                playbackState = Player.STATE_IDLE,
                hasCurrentMediaItem = true,
                hasActivePlaybackSession = true,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackToggleAction.RECOVER_MEDIA,
            resolvePlaybackToggleAction(
                playbackState = Player.STATE_IDLE,
                hasCurrentMediaItem = true,
                hasActivePlaybackSession = false,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackToggleAction.RECOVER_MEDIA,
            resolvePlaybackToggleAction(
                playbackState = Player.STATE_READY,
                hasCurrentMediaItem = true,
                hasActivePlaybackSession = true,
                hasPlayerError = true,
            ),
        )
        assertEquals(
            PlaybackToggleAction.TOGGLE_PLAY_WHEN_READY,
            resolvePlaybackToggleAction(
                playbackState = Player.STATE_READY,
                hasCurrentMediaItem = true,
                hasActivePlaybackSession = true,
                hasPlayerError = false,
            ),
        )
    }

    @Test
    fun resolvePlaybackAutoRecoveryAction_reloadsOnServiceLossAndGuardsLoadingOrError() {
        assertEquals(
            PlaybackAutoRecoveryAction.NONE,
            resolvePlaybackAutoRecoveryAction(
                currentItemId = "item-1",
                isLoading = true,
                hasPendingMediaLaunch = false,
                hasUiError = false,
                controllerMediaItemId = null,
                playbackState = Player.STATE_IDLE,
                hasActivePlaybackSession = false,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackAutoRecoveryAction.NONE,
            resolvePlaybackAutoRecoveryAction(
                currentItemId = "item-1",
                isLoading = false,
                hasPendingMediaLaunch = false,
                hasUiError = true,
                controllerMediaItemId = null,
                playbackState = Player.STATE_IDLE,
                hasActivePlaybackSession = false,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackAutoRecoveryAction.RELOAD_MEDIA_PAUSED,
            resolvePlaybackAutoRecoveryAction(
                currentItemId = "item-1",
                isLoading = false,
                hasPendingMediaLaunch = false,
                hasUiError = false,
                controllerMediaItemId = null,
                playbackState = Player.STATE_IDLE,
                hasActivePlaybackSession = false,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackAutoRecoveryAction.PREPARE_IN_PLACE,
            resolvePlaybackAutoRecoveryAction(
                currentItemId = "item-1",
                isLoading = false,
                hasPendingMediaLaunch = false,
                hasUiError = false,
                controllerMediaItemId = "item-1",
                playbackState = Player.STATE_IDLE,
                hasActivePlaybackSession = true,
                hasPlayerError = false,
            ),
        )
        assertEquals(
            PlaybackAutoRecoveryAction.NONE,
            resolvePlaybackAutoRecoveryAction(
                currentItemId = "item-1",
                isLoading = false,
                hasPendingMediaLaunch = false,
                hasUiError = false,
                controllerMediaItemId = "item-1",
                playbackState = Player.STATE_READY,
                hasActivePlaybackSession = true,
                hasPlayerError = false,
            ),
        )
    }

    @Test
    fun currentPositionForItem_acceptsConfirmedZeroAndIgnoresUnknownOrMismatchedSamples() {
        assertEquals(
            125_000L,
            currentPositionForItem(
                controllerItemId = "ep-1",
                controllerPositionMs = 125_000L,
                expectedItemId = "ep-1",
            ),
        )
        // 切集窗口内 controller 仍播上一集时，不得把上一集的进度污染到下一集
        assertNull(
            currentPositionForItem(
                controllerItemId = "ep-1",
                controllerPositionMs = 125_000L,
                expectedItemId = "ep-2",
            ),
        )
        assertNull(
            currentPositionForItem(
                controllerItemId = null,
                controllerPositionMs = 125_000L,
                expectedItemId = "ep-1",
            ),
        )
        assertNull(
            currentPositionForItem(
                controllerItemId = "ep-1",
                controllerPositionMs = 0L,
                expectedItemId = "ep-1",
            ),
        )
        assertEquals(0L, currentPositionForItem("ep-1", 0L, "ep-1", isPositionConfirmed = true))
        assertNull(currentPositionForItem("ep-1", C.TIME_UNSET, "ep-1", isPositionConfirmed = true))
    }

    @Test
    fun resolvePostResumeErrorRecovery_skipsOnExitAndRespectsPauseIntent() {
        // 退出过渡期到达的晚到错误严禁重新拉起会话
        assertEquals(
            PostResumeErrorRecovery.NONE,
            resolvePostResumeErrorRecovery(
                isExitingPlayback = true,
                resumedAtMs = 100L,
                isRecoverableError = true,
                pausedByLifecycle = true,
                controllerPlayWhenReady = true,
            ),
        )
        // 不可恢复错误或未授权自愈不自动重拉
        assertEquals(
            PostResumeErrorRecovery.NONE,
            resolvePostResumeErrorRecovery(
                isExitingPlayback = false,
                resumedAtMs = 100L,
                isRecoverableError = false,
                pausedByLifecycle = true,
                controllerPlayWhenReady = true,
            ),
        )
        // 用户手动暂停息屏后亮屏遇底层连接重置：仅静默恢复到暂停态，不得突然出声
        assertEquals(
            PostResumeErrorRecovery.RECOVER_PAUSED,
            resolvePostResumeErrorRecovery(
                isExitingPlayback = false,
                resumedAtMs = 100L,
                isRecoverableError = true,
                pausedByLifecycle = false,
                controllerPlayWhenReady = false,
            ),
        )
        // 用户息屏前在播或已点播放（playWhenReady=true）：恢复并继续播放
        assertEquals(
            PostResumeErrorRecovery.RECOVER_AND_PLAY,
            resolvePostResumeErrorRecovery(
                isExitingPlayback = false,
                resumedAtMs = 100L,
                isRecoverableError = true,
                pausedByLifecycle = true,
                controllerPlayWhenReady = false,
            ),
        )
        assertEquals(
            PostResumeErrorRecovery.RECOVER_AND_PLAY,
            resolvePostResumeErrorRecovery(
                isExitingPlayback = false,
                resumedAtMs = 100L,
                isRecoverableError = true,
                pausedByLifecycle = false,
                controllerPlayWhenReady = true,
            ),
        )
    }

    @Test
    fun postResumeRecovery_remainsEligibleUntilTheServiceConfirmsNewProgress() {
        assertEquals(
            PostResumeErrorRecovery.RECOVER_AND_PLAY,
            resolvePostResumeErrorRecovery(false, 100L, true, false, true, lastPlaybackAdvanceAtMs = 90L),
        )
        assertEquals(
            PostResumeErrorRecovery.NONE,
            resolvePostResumeErrorRecovery(false, 100L, true, false, true, lastPlaybackAdvanceAtMs = 101L),
        )
        assertEquals(
            PostResumeErrorRecovery.NONE,
            resolvePostResumeErrorRecovery(false, null, true, false, true),
        )
    }

    @Test
    fun shouldAutoPlayOnIdleRecovery_preservesExistingPlayIntentAcrossIpcWindow() {
        assertFalse(shouldAutoPlayOnIdleRecovery(pausedByLifecycle = false, controllerPlayWhenReady = false))
        assertTrue(shouldAutoPlayOnIdleRecovery(pausedByLifecycle = true, controllerPlayWhenReady = false))
        assertTrue(shouldAutoPlayOnIdleRecovery(pausedByLifecycle = false, controllerPlayWhenReady = true))
    }
}
