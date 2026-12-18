package com.vplay.android.ui.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withResumed
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.domain.repository.AppRelease
import com.vplay.android.domain.repository.ReleaseRepository
import com.vplay.android.domain.repository.UpdateVerificationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File

internal sealed interface UpdateStep {
    data object Offer : UpdateStep
    data class Downloading(val percent: Int) : UpdateStep
    data class Failed(val message: String) : UpdateStep
    data class Ready(val file: File, val action: InstallAction = InstallAction.Open) : UpdateStep
}

internal enum class InstallAction { Open, Permission, Retry }

class ReleaseUpdateViewModel(
    private val repository: ReleaseRepository,
    private val settings: SettingsStore,
    private val installed: String,
) : ViewModel() {
    var checking by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var available by mutableStateOf<AppRelease?>(null)
        private set
    internal var step by mutableStateOf<UpdateStep>(UpdateStep.Offer)
        private set
    private var downloadJob: Job? = null

    fun check(automatic: Boolean = false) {
        if (checking || available != null) return
        checking = true
        notice = null
        viewModelScope.launch {
            try {
                if (automatic) {
                    val due = runCatchingCancellable {
                        settings.reserveAutomaticUpdateCheck(System.currentTimeMillis())
                    }.getOrDefault(false)
                    if (!due) return@launch
                }
                runCatchingCancellable { repository.latest() }
                    .onSuccess { release ->
                        when {
                            release == null -> if (!automatic) notice = "暂未找到正式版本"
                            release.isNewerThan(installed) -> available = release
                            !automatic -> notice = "当前已是最新版本"
                        }
                    }
                    .onFailure { if (!automatic) notice = "无法检查更新，请稍后重试" }
            } finally {
                checking = false
            }
        }
    }

    internal fun download() {
        val release = available ?: return
        if (release.apk == null || (step !is UpdateStep.Offer && step !is UpdateStep.Failed)) return
        step = UpdateStep.Downloading(0)
        downloadJob = viewModelScope.launch {
            val result = runCatchingCancellable {
                repository.download(release) { percent ->
                    launch progress@{
                        val current = step as? UpdateStep.Downloading ?: return@progress
                        if (percent > current.percent) step = UpdateStep.Downloading(percent)
                    }
                }
            }
            ensureActive()
            step = result.fold(
                onSuccess = { UpdateStep.Ready(it) },
                onFailure = {
                    UpdateStep.Failed(
                        if (it is UpdateVerificationException) "安装包校验失败，请重新下载。"
                        else "下载失败，请检查网络和可用空间后重试。",
                    )
                },
            )
        }
    }

    internal fun installAction(action: InstallAction) {
        val ready = step as? UpdateStep.Ready ?: return
        step = ready.copy(action = action)
    }

    internal fun fileMissing() {
        step = UpdateStep.Failed("安装包已清理，请重新下载。")
    }

    fun dismiss() {
        downloadJob?.cancel()
        available = null
        step = UpdateStep.Offer
    }
}

@Composable
internal fun UpdateButton(updates: ReleaseUpdateViewModel) {
    updates.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(
        modifier = Modifier.fillMaxWidth(),
        enabled = !updates.checking,
        onClick = { updates.check() },
    ) { Text(if (updates.checking) "正在检查…" else "检查更新") }
}

internal fun installIntent(context: Context, apk: File): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
    return Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

@Composable
internal fun ReleaseDialog(updates: ReleaseUpdateViewModel) {
    val release = updates.available ?: return
    val step = updates.step
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val uriHandler = LocalUriHandler.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if ((updates.step as? UpdateStep.Ready)?.action == InstallAction.Permission) {
            updates.installAction(InstallAction.Open)
        }
    }

    // 仅在前台消费一次安装请求，返回应用或重建页面时不重复打开安装器。
    if (step is UpdateStep.Ready && step.action == InstallAction.Open) {
        LaunchedEffect(step, lifecycle) {
            lifecycle.withResumed {
                if (updates.step != step) return@withResumed
                when {
                    !step.file.isFile -> updates.fileMissing()
                    !context.packageManager.canRequestPackageInstalls() -> updates.installAction(InstallAction.Permission)
                    else -> {
                        updates.installAction(InstallAction.Retry)
                        try {
                            context.startActivity(installIntent(context, step.file))
                        } catch (_: RuntimeException) {
                            Toast.makeText(context, "无法打开系统安装界面", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = updates::dismiss,
        title = { Text("发现新版本 ${release.tag}") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (step) {
                    UpdateStep.Offer -> {
                        Text(release.notes.ifBlank { "有新的正式版本可用。" })
                        Text(
                            if (release.apk != null) "安装包 ${Formatter.formatFileSize(context, release.apk.size)} · 校验后由系统确认安装"
                            else "没有可直接校验的安装包，可前往 GitHub 查看。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    is UpdateStep.Downloading -> {
                        Text(if (step.percent == 100) "正在校验安装包…" else "正在下载 ${step.percent}%")
                        LinearProgressIndicator(progress = { step.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                    is UpdateStep.Failed -> Text(step.message, color = MaterialTheme.colorScheme.error)
                    is UpdateStep.Ready -> Text(when (step.action) {
                        InstallAction.Open -> "校验通过，正在打开安装界面…"
                        InstallAction.Permission -> "安装包已校验。请在系统设置中允许 Vplay 安装应用，返回后继续。"
                        InstallAction.Retry -> "安装包已校验。如已取消安装，可以重新打开系统安装界面。"
                    })
                }
            }
        },
        confirmButton = {
            when (step) {
                UpdateStep.Offer -> if (release.apk != null) {
                    TextButton(onClick = updates::download) { Text("立即更新") }
                } else {
                    TextButton(onClick = {
                        try {
                            uriHandler.openUri(release.pageUrl)
                            updates.dismiss()
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(context, "未找到能打开网页的应用", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("前往 GitHub 下载") }
                }
                is UpdateStep.Failed -> TextButton(onClick = updates::download) { Text("重新下载") }
                is UpdateStep.Ready -> when (step.action) {
                    InstallAction.Permission -> TextButton(onClick = {
                        try {
                            val source = "package:${context.packageName}".toUri()
                            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, source))
                        } catch (_: RuntimeException) {
                            Toast.makeText(context, "请在系统设置中允许 Vplay 安装应用", Toast.LENGTH_LONG).show()
                        }
                    }) { Text("前往设置") }
                    InstallAction.Retry -> TextButton(onClick = { updates.installAction(InstallAction.Open) }) {
                        Text("继续安装")
                    }
                    InstallAction.Open -> Unit
                }
                is UpdateStep.Downloading -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = updates::dismiss) {
                Text(when (step) {
                    UpdateStep.Offer -> "稍后"
                    is UpdateStep.Downloading -> "取消下载"
                    else -> "关闭"
                })
            }
        },
    )
}
