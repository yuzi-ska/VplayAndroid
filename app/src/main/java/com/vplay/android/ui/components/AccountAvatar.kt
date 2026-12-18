/*
 * 创建时间：2026-07-10 00:00:00
 *
 * 账号头像：优先显示 Emby 用户头像，网络失败时保留本地首字母占位。
 */

package com.vplay.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.EmbySession

@Composable
fun AccountAvatar(
    session: EmbySession,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val label = session.displayAlias
        .ifBlank { session.username }
        .ifBlank { "V" }
        .first()
        .uppercaseChar()
        .toString()
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            fontWeight = FontWeight.Bold,
        )
        EmbyUserImage(
            session = session,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape),
            contentDescription = session.username.ifBlank { "账号头像" },
        )
    }
}
