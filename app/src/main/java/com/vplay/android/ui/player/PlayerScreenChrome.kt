/*
 * 创建时间：2026-09-19 12:20:00
 *
 * 播放器覆盖层与控件外壳：加载态、错误覆盖卡片与详情弹层、切集失败的行内提示、跳过片头/片尾按钮。
 *
 * 从 PlayerScreen 拆出的原因：这些是"覆盖在画面上的东西长什么样"，不参与播放状态机与手势编排。
 *
 * 错误态遵循成熟播放器的做法（Media3 demo 把消息叠在画面上并保留控制栏、Findroid 用局部 ErrorCard）：
 * 覆盖卡片而不是整屏替换页，主文案按失败类别一句人话，MIME/codec/错误码收进「详情」并可复制。
 */

package com.vplay.android.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vplay.android.R
import com.vplay.android.domain.playback.SkipAction
import com.vplay.android.ui.components.VplayOutlinedCard
import kotlinx.coroutines.delay

/** 播放器覆盖层统一底色：画面是纯黑，浮层要比画面亮一档才分得开层级。 */
internal val PlayerOverlayBackground = Color(0xFF121212)

@Composable
internal fun LoadingDisplay() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.material3.CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.padding(16.dp))
            Text(
                text = "加载中...",
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

/**
 * 错误覆盖卡片：叠在画面上，画面与 Media3 控制栏都保留。
 *
 * 主文案按 [PlayerFailureKind] 取 `player_error_*` 资源，一句结论、零技术术语；
 * 不可恢复的两类（杜比视界、无可播视频轨）不给「重试」——重试必然得到同样结果，是假希望。
 *
 * 浮层固定深色，所以整卡套一层 darkColorScheme：画面底色是写死的 PlayerOverlayBackground，
 * 而 error/primary 若跟随系统与动态取色，浅色主题下取到的是按浅表面配色的 #B3261E/#6750A4，
 * 压到 #121212 上只剩约 2.9:1，图标与按钮文字都不达标。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerErrorCard(
    error: PlayerPlaybackError,
    onRetry: () -> Unit,
    onDetails: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 浮层固定深色，整卡套一层 darkColorScheme：底色是写死的 PlayerOverlayBackground，
    // error/primary 若跟随系统与动态取色，浅色主题下拿到的是按浅表面配的 #B3261E/#6750A4，
    // 压到 #121212 上只剩约 2.9:1，图标与按钮文字都不达标。
    MaterialTheme(colorScheme = darkColorScheme()) {
        VplayOutlinedCard(
            // 先给左右留白再限宽：只写 widthIn 时动作行的 fillMaxWidth 会把卡片顶到屏幕两边
            modifier = modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
            colors = CardDefaults.outlinedCardColors(
                containerColor = PlayerOverlayBackground.copy(alpha = 0.95f),
                contentColor = Color.White,
            ),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.align(Alignment.CenterHorizontally).size(36.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            Text(
                text = stringResource(error.kind.messageRes),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                textAlign = TextAlign.Center,
                // 错误是被动出现的，用户可能正把手机放在一边听：不播报就只表现为「声音停了」。
                // 只把播报范围给这一句结论，不给整张卡片，免得 TalkBack 连按钮一起念。
                // Polite 而非 Assertive：不打断用户当前正在读的内容。
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            // FlowRow 而非单 Row：三枚按钮在长译文（英/印尼语与 RTL 伪本地化普遍 +30%）下会互相挤压
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = onDetails) {
                    Text(stringResource(R.string.player_error_details))
                }
                TextButton(onClick = onBack) {
                    Text(stringResource(R.string.player_error_back))
                }
                if (error.kind.recoverable) {
                    Button(
                        onClick = onRetry,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(stringResource(R.string.player_error_retry))
                    }
                }
            }
        }
    }
}

/**
 * 错误详情：定位信息（MIME、codec 串、档位、本机解码器、Media3 错误码、itemId）只在这里出现，
 * 等宽、可滚动、可复制给服务器管理员——这是成熟播放器把技术细节挡在主文案之外的标准做法。
 */
@Composable
internal fun PlayerErrorDetailDialog(
    error: PlayerPlaybackError,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val detailsLabel = stringResource(R.string.player_error_details_title)
    // 与错误卡片同理：底色写死为 PlayerOverlayBackground，按钮取色必须同属深色方案
    MaterialTheme(colorScheme = darkColorScheme()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = PlayerOverlayBackground,
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(stringResource(R.string.player_error_details_title)) },
            text = {
                Text(
                    text = error.detail,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(detailsLabel, error.detail))
                    Toast.makeText(context, R.string.player_error_copied, Toast.LENGTH_SHORT).show()
                }) {
                    Text(stringResource(R.string.player_error_copy))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.player_error_close))
                }
            },
        )
    }
}

/** 行内轻提示：文案只给资源 id，3 秒自动收起，不打断当前播放 */
@Composable
internal fun PlaylistErrorMessage(
    @StringRes messageRes: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(messageRes) {
        delay(3_000L)
        onDismiss()
    }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.inverseSurface,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 4.dp,
    ) {
        Text(
            text = stringResource(messageRes),
            color = MaterialTheme.colorScheme.inverseOnSurface,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/** 跳过片头/片尾按钮 */
@Composable
internal fun SkipActionButton(
    action: SkipAction,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = when (action) {
        SkipAction.INTRO -> "跳过片头"
        SkipAction.CREDITS -> "跳过片尾"
    }
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Black.copy(alpha = 0.66f),
            contentColor = Color.White,
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier,
    ) {
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

internal fun rotationButtonContentDescriptionRes(
    landscapeFullscreen: Boolean,
): Int = if (landscapeFullscreen) {
    R.string.player_unlock_landscape
} else {
    R.string.player_lock_landscape
}
