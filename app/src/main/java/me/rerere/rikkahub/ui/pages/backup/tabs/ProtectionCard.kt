package me.rerere.rikkahub.ui.pages.backup.tabs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.sync.DevelopmentBackup

private class LocalBackupTree : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun ProtectionCard() {
    val context = LocalContext.current
    val status by DevelopmentBackup.status.collectAsStateWithLifecycle()
    val globalTask by me.rerere.rikkahub.data.sync.BackupTasks.state.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var tree by remember(context) { mutableStateOf(DevelopmentBackup.tree(context)) }
    var scheduled by remember(context) { mutableStateOf(DevelopmentBackup.enabled(context)) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(remember { LocalBackupTree() }) { uri ->
        if (uri != null) {
            val accepted = runCatching { DevelopmentBackup.choose(context, uri) }.getOrDefault(false)
            tree = DevelopmentBackup.tree(context)
            error = if (accepted) null else "无法保存目录权限，请重新选择可读写的本地文件夹。"
        }
    }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Card(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
                expanded = !expanded
            }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text("开发保护", style = type.titleMedium)
                Text(
                    (if (tree == null) "未选目录" else "本地完整备份") +
                        (if (scheduled) " · AI 预约已开" else " · AI 预约已关"),
                    style = type.bodySmall, color = colors.onSurfaceVariant
                )
            }
            Text(if (expanded) "收起" else "展开", color = colors.primary)
        }
        if (expanded) {
            val directory = tree
            val spaceHint by produceState<String?>(null, context, status) {
                value = withContext(Dispatchers.IO) {
                    runCatching { DevelopmentBackup.spaceHint(context) }.getOrNull()
                }
            }
            val folder by produceState<String?>(null, directory, context) {
                value = null
                if (directory != null) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            val id = DocumentsContract.getTreeDocumentId(directory)
                            val document = DocumentsContract.buildDocumentUriUsingTree(directory, id)
                            val column = DocumentsContract.Document.COLUMN_DISPLAY_NAME
                            context.contentResolver.query(document, arrayOf(column), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }.getOrNull()
                    }
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "本地完整备份包含聊天记录和敏感设置。请选择私人目录，请勿分享备份文件。",
                    color = colors.error, style = type.bodyMedium
                )
                Text(
                    if (directory == null) "尚未选择本地文件夹"
                    else "保存到：${folder?.takeIf { it.isNotBlank() } ?: directory.lastPathSegment ?: directory}",
                    style = type.bodyMedium
                )
                Text("正常情况下，本目录仅保留最新的一份有效备份。", style = type.bodySmall)
                spaceHint?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant) }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        error = null
                        runCatching { picker.launch(directory) }
                            .onFailure { error = "无法打开系统文件夹选择器。" }
                    }
                ) { Text(if (directory == null) "选择本地文件夹" else "更换文件夹") }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = directory != null,
                    onClick = {
                        error = if (DevelopmentBackup.manual(context)) null
                        else "本次备份未启动，请检查目录权限或稍后重试。"
                    }
                ) { Text("立即完整备份") }
                error?.let { Text(it, style = type.bodySmall, color = colors.error) }
                Text("当前实例：${context.packageName} · V${me.rerere.rikkahub.BuildConfig.VERSION_CODE}", style = type.bodySmall)
                val activeTask = globalTask
                Text("当前状态：" + (activeTask?.let { "${it.kind} · ${it.summary}" } ?: status.ifBlank { "空闲" }), style = type.bodyMedium)
                if (androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled().not()) {
                    Text("通知未开启，请在这里核实备份结果后再更新。", color = colors.error, style = type.bodySmall)
                }
                Text(
                    "上次结果：${DevelopmentBackup.last(context).ifBlank { "暂无记录" }}",
                    style = type.bodySmall, color = colors.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = scheduled,
                        role = Role.Switch,
                        onValueChange = {
                            DevelopmentBackup.enable(context, it)
                            scheduled = DevelopmentBackup.enabled(context)
                        }
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("允许 AI 预约备份", style = type.titleSmall)
                        Text(
                            "仅限主对话。保存最终回复后执行，不会安装应用。关闭可撤销尚未发布的预约；已开始写入的文件会继续处理。不影响手动备份。",
                            style = type.bodySmall, color = colors.onSurfaceVariant
                        )
                    }
                    Switch(checked = scheduled, onCheckedChange = null)
                }
            }
        }
    }
}
