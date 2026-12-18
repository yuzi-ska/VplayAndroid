/*
 * 将 PlayerView 收到的前后项命令映射到应用队列。
 * Compose 播控直接调用 PlayerViewModel，系统 MediaSession 绑定 ExoPlayer。
 */

package com.vplay.android.ui.player

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player

fun createQueueCommandsPlayer(
    player: Player,
    hasNext: () -> Boolean,
    onNext: () -> Unit,
    hasPrevious: () -> Boolean,
    onPrevious: () -> Unit,
): Player = object : ForwardingPlayer(player) {
    override fun isCommandAvailable(command: Int): Boolean =
        if (isQueueSeekCommand(command)) {
            isQueueCommandAllowed(command, hasNext(), hasPrevious())
        } else {
            super.isCommandAvailable(command)
        }

    override fun getAvailableCommands(): Player.Commands {
        val superCommands = super.getAvailableCommands()
        val builder = Player.Commands.Builder()
        // 决策与 isCommandAvailable 共用同一函数，保证 Player 契约两口径恒一致；
        // add 幂等，重复添加无害
        for (index in 0 until superCommands.size()) {
            val command = superCommands.get(index)
            if (isQueueCommandAllowed(command, hasNext(), hasPrevious())) {
                builder.add(command)
            }
        }
        // media3 单条目 timeline 的 super 集不含 SEEK_TO_NEXT，这里按状态补入
        for (command in QUEUE_SEEK_COMMANDS) {
            if (isQueueCommandAllowed(command, hasNext(), hasPrevious())) {
                builder.add(command)
            }
        }
        return builder.build()
    }

    // 应用层切集（switchTo 重建单 MediaItem），media3 timeline 不承载队列。
    override fun seekToNext() = onNext()

    override fun seekToNextMediaItem() = onNext()

    override fun seekToPrevious() = onPrevious()

    override fun seekToPreviousMediaItem() = onPrevious()
}

internal val QUEUE_SEEK_COMMANDS =
    intArrayOf(
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    )

internal fun isQueueSeekCommand(command: Int): Boolean = when (command) {
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    -> true
    else -> false
}

/**
 * 队列命令决策矩阵（纯函数，JVM 可测）：
 * 四个 SEEK 命令完全由应用层队列状态决定——media3 对单条可 seek 的 MediaItem 恒报
 * SEEK_TO_PREVIOUS 可用（原生语义"回本集开头"）、恒不报 SEEK_TO_NEXT，叠加式写法会让
 * 首集/队首/无队列场景的 prev 键亮着却点击无效。非队列命令本层不否决（交还 super 判定）。
 */
internal fun isQueueCommandAllowed(
    command: Int,
    hasNext: Boolean,
    hasPrevious: Boolean,
): Boolean = when (command) {
    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> hasNext
    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> hasPrevious
    else -> true
}
