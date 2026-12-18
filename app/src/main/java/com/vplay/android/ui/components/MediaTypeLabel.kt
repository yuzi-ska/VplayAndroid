package com.vplay.android.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vplay.android.R

/** 协议类型只参与业务判断；未知类型隐藏，避免把实现字段显示给用户。 */
@Composable
fun mediaTypeLabel(type: String?): String? = when (type?.lowercase(java.util.Locale.ROOT)) {
    "movie", "movies" -> stringResource(R.string.media_type_movie)
    "series", "tvshows" -> stringResource(R.string.media_type_series)
    "season" -> stringResource(R.string.media_type_season)
    "episode" -> stringResource(R.string.media_type_episode)
    "music", "audio" -> stringResource(R.string.media_type_music)
    else -> null
}
