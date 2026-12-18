/*
 * 创建时间：2026-07-03 16:50:00
 *
 * 设置屏幕：底栏顶级 tab（无返回按钮，对齐收藏页形态）。缓存占用展示、清除缓存和
 * 缓存上限滑块。
 *
 * 交互约定：
 * - 清除缓存为不可逆动作，走 AlertDialog 二次确认；账号退出和删除在首页头像菜单处理
 * - 上限用区间滑块：拖动中只更新本地显示，松手（onValueChangeFinished）才写入存储，
 *   避免拖动过程高频写 DataStore
 * - 图片缓存上限是 Coil 构建期参数，修改后提示重启应用生效
 */

package com.vplay.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.BuildConfig
import com.vplay.android.R
import com.vplay.android.data.settings.DATA_CACHE_LIMIT_MAX_BYTES
import com.vplay.android.data.settings.DATA_CACHE_LIMIT_MIN_BYTES
import com.vplay.android.data.settings.DATA_CACHE_LIMIT_STEP_BYTES
import com.vplay.android.data.settings.DANMAKU_DENSITY_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_DENSITY_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_DENSITY_STEP_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_MIN_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_STEP_PERCENT
import com.vplay.android.data.settings.danmakuSliderSteps
import com.vplay.android.data.settings.snapDanmakuPercent
import com.vplay.android.data.settings.IMAGE_CACHE_LIMIT_MAX_BYTES
import com.vplay.android.data.settings.IMAGE_CACHE_LIMIT_MIN_BYTES
import com.vplay.android.data.settings.IMAGE_CACHE_LIMIT_STEP_BYTES
import com.vplay.android.data.settings.MEGABYTE
import com.vplay.android.data.settings.PreferredSubtitleLanguage
import com.vplay.android.data.settings.DanmakuService
import com.vplay.android.ui.components.PasswordKeyboardOptions
import com.vplay.android.ui.components.PlainHttpWarning
import com.vplay.android.ui.components.ServerUrlKeyboardOptions
import com.vplay.android.ui.components.isPlainHttpServerUrl
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.VplayOutlinedCard
import com.vplay.android.ui.components.VplaySlider

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    updates: ReleaseUpdateViewModel,
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
    bottomTabRefreshToken: Long? = null,
    onBottomTabRefreshConsumed: (Long) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var activeSourceSheet by remember { mutableStateOf<HomeSourceKind?>(null) }
    // 「查看详细」弹窗的原文：设置项落盘/清缓存失败时才有值
    var detailDialog by remember { mutableStateOf<String?>(null) }

    val topAppBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(topAppBarState)

    LaunchedEffect(bottomTabRefreshToken) {
        bottomTabRefreshToken?.let { token ->
            viewModel.refreshFromBottomTab()
            onBottomTabRefreshConsumed(token)
        }
    }

    val message = uiState.message
    val messageDetail = uiState.messageDetail
    // 先消费状态再展示：离开/重进页面不会重放同一条提示。
    // 展示由局部快照驱动，避免消费引发的重组（key 变 null）取消正在显示的 Snackbar
    var pendingMessage by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(message) {
        if (message != null) {
            pendingMessage = message to messageDetail
            viewModel.consumeMessage()
        }
    }
    LaunchedEffect(pendingMessage) {
        val pending = pendingMessage ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = pending.first,
            actionLabel = "查看详细".takeIf { pending.second != null },
            withDismissAction = pending.second != null,
        )
        pendingMessage = null
        if (result == SnackbarResult.ActionPerformed) {
            detailDialog = pending.second
        }
    }
    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }

    Scaffold(
        topBar = {
            LargeTopAppBar(
                title = { Text("设置") },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            SettingsSectionTitle("存储")
            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                CacheUsageRow(label = "图片缓存", sizeText = formatCacheSize(uiState.imageCacheBytes))
                Spacer(modifier = Modifier.height(8.dp))
                CacheUsageRow(label = "数据缓存", sizeText = formatCacheSize(uiState.dataCacheBytes))
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedButton(
                    onClick = { showClearCacheDialog = true },
                    enabled = !uiState.isClearingCache,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (uiState.isClearingCache) "清除中..." else "清除缓存")
                }
            }

            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                CacheLimitSlider(
                    title = "图片缓存上限",
                    limitBytes = uiState.imageCacheLimitBytes,
                    minBytes = IMAGE_CACHE_LIMIT_MIN_BYTES,
                    maxBytes = IMAGE_CACHE_LIMIT_MAX_BYTES,
                    stepBytes = IMAGE_CACHE_LIMIT_STEP_BYTES,
                    onLimitChangeFinished = viewModel::setImageCacheLimit,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "修改后重启应用生效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(16.dp))
                CacheLimitSlider(
                    title = "数据缓存上限",
                    limitBytes = uiState.dataCacheLimitBytes,
                    minBytes = DATA_CACHE_LIMIT_MIN_BYTES,
                    maxBytes = DATA_CACHE_LIMIT_MAX_BYTES,
                    stepBytes = DATA_CACHE_LIMIT_STEP_BYTES,
                    onLimitChangeFinished = viewModel::setDataCacheLimit,
                )
            }

            SettingsSectionTitle("外观")
            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "莫奈取色",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Switch(
                        checked = uiState.monetColorEnabled,
                        onCheckedChange = viewModel::setMonetColorEnabled,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "开启后全局跟随系统壁纸与海报主色动态配色；关闭或取色失败时使用默认主题色。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSectionTitle("播放")
            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                PreferredSubtitleLanguageRow(
                    selectedCode = uiState.preferredSubtitleLanguage,
                    onSelect = viewModel::setPreferredSubtitleLanguage,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "起播时若存在匹配语言的字幕将自动选择；Emby 服务端也有用户级字幕偏好，当前使用本地设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSectionTitle("首页")
            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                HomeSourceButtonRow(
                    title = "精选轮播来源",
                    contentDescription = "选择精选来源",
                    selectedViewIds = uiState.sourceViewIds(HomeSourceKind.FeaturedCarousel),
                    onClick = { activeSourceSheet = HomeSourceKind.FeaturedCarousel },
                )
                Spacer(modifier = Modifier.height(16.dp))
                HomeSourceButtonRow(
                    title = "继续观看来源",
                    contentDescription = "选择继续观看来源",
                    selectedViewIds = uiState.sourceViewIds(HomeSourceKind.ContinueWatching),
                    onClick = { activeSourceSheet = HomeSourceKind.ContinueWatching },
                )
                Spacer(modifier = Modifier.height(16.dp))
                HomeSourceButtonRow(
                    title = "最新媒体来源",
                    contentDescription = "选择最新媒体来源",
                    selectedViewIds = uiState.sourceViewIds(HomeSourceKind.LatestMedia),
                    onClick = { activeSourceSheet = HomeSourceKind.LatestMedia },
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "默认全部媒体库；取消勾选即排除该库，下次回到首页生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSectionTitle(stringResource(R.string.danmaku_title))
            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                DanmakuServiceRow(uiState.danmakuService, uiState.savingDanmakuService, viewModel::saveDanmakuService)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.danmaku_enabled),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Switch(
                        checked = uiState.danmakuPreferences.enabled,
                        onCheckedChange = viewModel::setDanmakuEnabled,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                DanmakuPreferenceSlider(
                    title = stringResource(R.string.danmaku_font_size),
                    valuePercent = uiState.danmakuPreferences.fontScalePercent,
                    minPercent = DANMAKU_FONT_SCALE_MIN_PERCENT,
                    maxPercent = DANMAKU_FONT_SCALE_MAX_PERCENT,
                    stepPercent = DANMAKU_FONT_SCALE_STEP_PERCENT,
                    onPreview = { percent ->
                        viewModel.previewDanmakuPreferences(
                            uiState.danmakuPreferences.copy(fontScalePercent = percent),
                        )
                    },
                    onCommit = viewModel::commitDanmakuPreferences,
                )
                DanmakuPreferenceSlider(
                    title = stringResource(R.string.danmaku_density),
                    valuePercent = uiState.danmakuPreferences.densityPercent,
                    minPercent = DANMAKU_DENSITY_MIN_PERCENT,
                    maxPercent = DANMAKU_DENSITY_MAX_PERCENT,
                    stepPercent = DANMAKU_DENSITY_STEP_PERCENT,
                    hint = stringResource(R.string.danmaku_density_hint),
                    onPreview = { percent ->
                        viewModel.previewDanmakuPreferences(
                            uiState.danmakuPreferences.copy(densityPercent = percent),
                        )
                    },
                    onCommit = viewModel::commitDanmakuPreferences,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.danmaku_settings_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSectionTitle(stringResource(R.string.settings_about_section))
            VplayOutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.settings_version_label),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = formatAppVersionLabel(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                UpdateButton(updates)
            }
            }
        }
    }

    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = { Text("清除缓存") },
            text = { Text("将删除已缓存的图片与页面数据，下次浏览需要重新下载。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheDialog = false
                        viewModel.clearCache()
                    },
                ) {
                    Text("清除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    activeSourceSheet?.let { kind ->
        HomeSourceSelectionSheet(
            title = kind.sheetTitle(),
            libraryViews = uiState.libraryViews,
            selectedViewIds = uiState.sourceViewIds(kind),
            onToggle = { viewModel.toggleHomeSourceView(kind, it) },
            onReset = { viewModel.clearHomeSourceViews(kind) },
            onDismiss = { activeSourceSheet = null },
        )
    }

}

/**
 * 设置页弹幕参数滑块（浅色主题）：拖动中只回调预览，松手才落盘，
 * 与播放器面板同一份偏好，下次进入播放器生效。
 */
@Composable
private fun DanmakuPreferenceSlider(
    title: String,
    valuePercent: Int,
    minPercent: Int,
    maxPercent: Int,
    stepPercent: Int,
    onPreview: (Int) -> Unit,
    onCommit: () -> Unit,
    hint: String? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.danmaku_percent_value, valuePercent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        VplaySlider(
            value = valuePercent.toFloat(),
            onValueChange = { raw ->
                onPreview(snapDanmakuPercent(raw, minPercent, maxPercent, stepPercent))
            },
            onValueChangeFinished = onCommit,
            valueRange = minPercent.toFloat()..maxPercent.toFloat(),
            steps = danmakuSliderSteps(minPercent, maxPercent, stepPercent),
            modifier = Modifier.fillMaxWidth(),
        )
        hint?.let { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 将构建变体的版本名与单调递增的版本号放进同一行，便于用户反馈时定位安装包。 */
internal fun formatAppVersionLabel(versionName: String, versionCode: Int): String =
    "v$versionName ($versionCode)"

@Composable
internal fun DanmakuServiceRow(service: DanmakuService, saving: Boolean, onSave: (DanmakuService) -> Unit) {
    var draft by remember(service) { mutableStateOf<DanmakuService?>(null) }
    val baseUrl = service.baseUrl
    val host = service.host
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Dandan API", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = when {
                    baseUrl.isEmpty() -> "未配置"
                    isPlainHttpServerUrl(baseUrl) -> "$host（明文）"
                    else -> host
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(enabled = !saving, onClick = {
            draft = if (service.legacy) DanmakuService(legacy = true) else service
        }) {
            Text(if (baseUrl.isEmpty()) "添加" else "更改")
        }
    }
    val value = draft ?: return
    val normalized = value.normalized()
    val addressInvalid = value.copy(token = "").normalized() == null
    val tokenInvalid = !addressInvalid && normalized == null
    AlertDialog(
        onDismissRequest = { draft = null },
        title = { Text("配置 Dandan API") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (service.legacy) {
                    Text("旧配置仍在使用。更改时请分别填写服务地址和令牌。")
                }
                OutlinedTextField(
                    value = value.baseUrl,
                    onValueChange = { draft = value.withAddress(it) },
                    label = { Text("服务地址") },
                    placeholder = { Text("https://example.com") },
                    keyboardOptions = ServerUrlKeyboardOptions,
                    singleLine = true,
                    isError = addressInvalid,
                    supportingText = {
                        Text(
                            if (addressInvalid) "请填写完整的 HTTP 或 HTTPS 地址，不含账号、查询参数或片段"
                            else "可保留部署子目录，令牌填在下方",
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = value.token,
                    onValueChange = { draft = value.copy(token = it) },
                    label = { Text("用户令牌（可选）") },
                    keyboardOptions = PasswordKeyboardOptions,
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    isError = tokenInvalid,
                    supportingText = {
                        Text(when {
                            tokenInvalid && value.baseUrl.isBlank() -> "请先填写服务地址"
                            tokenInvalid -> "请填写单个令牌，勿粘贴完整链接"
                            else -> "danmu_api 通过请求路径校验令牌"
                        })
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                PlainHttpWarning(value.baseUrl)
                Text(
                    "开启弹幕后，文件名、片名和集号等匹配信息会发给该服务。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (baseUrl.isNotEmpty() && value != DanmakuService()) {
                    TextButton(onClick = { draft = DanmakuService() }) { Text("清空配置") }
                } else if (baseUrl.isNotEmpty()) {
                    Text("保存后将清空弹幕配置", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !value.legacy && normalized != null && normalized != service,
                onClick = { onSave(value); draft = null },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { draft = null }) { Text("取消") } },
    )
}

private fun HomeSourceKind.sheetTitle(): String = when (this) {
    HomeSourceKind.FeaturedCarousel -> "选择精选来源"
    HomeSourceKind.ContinueWatching -> "选择继续观看来源"
    HomeSourceKind.LatestMedia -> "选择最新媒体来源"
}

@Composable
private fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun PreferredSubtitleLanguageRow(
    selectedCode: String,
    onSelect: (String) -> Unit,
) {
    val selected = PreferredSubtitleLanguage.fromCode(selectedCode)
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "首选字幕语言",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = selected.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            OutlinedButton(onClick = { expanded = true }) {
                Text(selected.label)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                PreferredSubtitleLanguage.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = {
                            expanded = false
                            onSelect(option.code)
                        },
                        trailingIcon = {
                            if (option == selected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CacheUsageRow(label: String, sizeText: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = sizeText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 缓存上限滑块：以 MB 为刻度的离散区间；拖动中只动本地值，松手才落盘。
 */
@Composable
private fun CacheLimitSlider(
    title: String,
    limitBytes: Long,
    minBytes: Long,
    maxBytes: Long,
    stepBytes: Long,
    onLimitChangeFinished: (Long) -> Unit,
) {
    val minMb = (minBytes / MEGABYTE).toFloat()
    val maxMb = (maxBytes / MEGABYTE).toFloat()
    val stepMb = (stepBytes / MEGABYTE).toFloat()
    // 存储值可能来自旧档位/默认值，先收进区间再对齐步进
    val initialMb = (limitBytes / MEGABYTE).toFloat().coerceIn(minMb, maxMb)
    var sliderMb by remember(limitBytes) { mutableFloatStateOf(initialMb) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = formatCacheSize(sliderMb.toLong() * MEGABYTE),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    VplaySlider(
        value = sliderMb,
        onValueChange = { raw ->
            // 对齐步进刻度，显示值与最终落盘值一致
            sliderMb = (Math.round(raw / stepMb) * stepMb).coerceIn(minMb, maxMb)
        },
        onValueChangeFinished = {
            onLimitChangeFinished(sliderMb.toLong() * MEGABYTE)
        },
        valueRange = minMb..maxMb,
        steps = ((maxMb - minMb) / stepMb).toInt() - 1,
        modifier = Modifier.fillMaxWidth(),
    )
}
