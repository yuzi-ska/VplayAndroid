/*
 * 播放器队列命令决策矩阵的行为测试：
 * media3 对单条可 seek 的 MediaItem 恒报 SEEK_TO_PREVIOUS 可用（原生语义"回本集开头"）、
 * 恒不报 SEEK_TO_NEXT，与播放列表语义相悖。决策函数必须让四个 SEEK 命令完全跟随
 * 应用层队列状态（覆盖而非叠加），首集/队首/队尾/无队列各自得到正确的键可用性。
 */

package com.vplay.android.ui.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerQueueCommandsTest {
    @Test
    fun availableCommands_readsQueueOnceAndPreservesOrdinaryCommands() {
        val base = Player.Commands.Builder().add(Player.COMMAND_PLAY_PAUSE)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS).build()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            if (method.name == "getAvailableCommands") base else null
        } as Player
        var next = 0
        var previous = 0
        val wrapper = createQueueCommandsPlayer(player, { next++; true }, {}, { previous++; false }, {})
        val commands = wrapper.availableCommands
        assertTrue(commands.contains(Player.COMMAND_PLAY_PAUSE))
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(false, commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertEquals(1, next)
        assertEquals(1, previous)
    }

    @Test
    fun movieWithoutQueue_nextAndPrevBothDenied() {
        listOf(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        ).forEach { command ->
            assertEquals(
                "command=$command",
                false,
                isQueueCommandAllowed(command, hasNext = false, hasPrevious = false),
            )
        }
    }

    @Test
    fun queueMiddle_bothDirectionsAllowed() {
        listOf(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        ).forEach { command ->
            assertEquals(
                "command=$command",
                true,
                isQueueCommandAllowed(command, hasNext = true, hasPrevious = true),
            )
        }
    }

    @Test
    fun firstEpisode_prevDeniedNextAllowed() {
        assertTrue(
            isQueueCommandAllowed(Player.COMMAND_SEEK_TO_NEXT, hasNext = true, hasPrevious = false),
        )
        assertEquals(
            false,
            isQueueCommandAllowed(Player.COMMAND_SEEK_TO_PREVIOUS, hasNext = true, hasPrevious = false),
        )
        assertEquals(
            false,
            isQueueCommandAllowed(
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                hasNext = true,
                hasPrevious = false,
            ),
        )
    }

    @Test
    fun lastEpisode_nextDeniedPrevAllowed() {
        assertEquals(
            false,
            isQueueCommandAllowed(Player.COMMAND_SEEK_TO_NEXT, hasNext = false, hasPrevious = true),
        )
        assertTrue(
            isQueueCommandAllowed(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                hasNext = false,
                hasPrevious = true,
            ),
        )
    }

    @Test
    fun nonQueueCommandsNeverDeniedByThisLayer() {
        // 非队列命令（如 PLAY_PAUSE）不归本决策层否决，交给 super 判定
        assertTrue(
            isQueueCommandAllowed(Player.COMMAND_PLAY_PAUSE, hasNext = false, hasPrevious = false),
        )
        assertTrue(
            isQueueSeekCommand(Player.COMMAND_SEEK_TO_NEXT),
        )
        org.junit.Assert.assertFalse(
            isQueueSeekCommand(Player.COMMAND_PLAY_PAUSE),
        )
    }
}
