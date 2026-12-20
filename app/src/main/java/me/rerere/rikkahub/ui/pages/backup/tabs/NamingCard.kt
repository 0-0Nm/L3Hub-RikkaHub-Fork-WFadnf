package me.rerere.rikkahub.ui.pages.backup.tabs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.sync.BackupNaming
import me.rerere.rikkahub.data.sync.LocalBackupName

private val namingPresets = listOf(
    "默认" to BackupNaming.DEFAULT,
    "按实例" to "{{app}}_{{instance}}_{{datetime}}",
    "按版本" to "{{app}}_{{versionName}}_{{datetime}}",
    "按别名" to "{{alias}}_{{type}}_{{datetime}}"
)

private val namingVariables = listOf(
    "应用" to "app", "实例" to "instance", "包名" to "package",
    "版本" to "version", "版本名" to "versionName", "别名" to "alias",
    "类型" to "type", "日期" to "date", "时间" to "time",
    "日期时间" to "datetime", "时间戳" to "timestamp",
    "年-月-日" to "date:YYYY-MM-DD", "时-分-秒" to "time:HH-mm-ss"
)

private fun namingField(text: String) = TextFieldValue(text, TextRange(text.length))

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NamingCard() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    var expanded by rememberSaveable { mutableStateOf(false) }
    var template by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(namingField(LocalBackupName.template(context)))
    }
    var alias by rememberSaveable { mutableStateOf(LocalBackupName.alias(context)) }
    var saved by remember { mutableStateOf<Boolean?>(null) }

    Card(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
                expanded = !expanded
            }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text("手动备份命名", style = type.titleMedium)
                Text("仅用于手动备份，不影响开发保护备份。", style = type.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            Text(if (expanded) "收起" else "展开", color = colors.primary)
        }
        if (expanded) {
            val preview = remember(context, template.text, alias) {
                try {
                    Result.success(LocalBackupName.render(context, template.text, alias))
                } catch (e: IllegalArgumentException) {
                    Result.failure<String>(e)
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("命名预设", style = type.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    namingPresets.forEach { (label, pattern) ->
                        AssistChip(onClick = {
                            template = namingField(pattern)
                            saved = null
                        }, label = { Text(label) })
                    }
                }
                OutlinedTextField(
                    value = template,
                    onValueChange = {
                        if (it.text != template.text) saved = null
                        template = it
                    },
                    label = { Text("文件名模板") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                    isError = preview.isFailure
                )
                Text("点按变量插入光标处，或替换选中的文字。", style = type.bodySmall,
                    color = colors.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    namingVariables.forEach { (label, name) ->
                        AssistChip(onClick = {
                            val token = "{{$name}}"
                            val range = template.selection
                            template = TextFieldValue(
                                template.text.replaceRange(range.min, range.max, token),
                                TextRange(range.min + token.length)
                            )
                            saved = null
                        }, label = { Text(label) })
                    }
                }
                OutlinedTextField(
                    value = alias,
                    onValueChange = {
                        alias = it
                        saved = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("实例别名（{{alias}}）") }
                )
                Text("文件名预览", style = type.titleSmall)
                Text(
                    preview.getOrElse { it.message?.takeIf { msg -> msg.isNotBlank() }
                        ?: "文件名无效，请检查模板和别名。" },
                    color = if (preview.isFailure) colors.error else colors.primary,
                    style = type.bodyMedium
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(onClick = {
                        template = namingField(BackupNaming.DEFAULT)
                        alias = ""
                        saved = null
                    }) { Text("恢复默认") }
                    Button(enabled = preview.isSuccess, onClick = {
                        saved = try {
                            LocalBackupName.render(context, template.text, alias)
                            LocalBackupName.save(context, template.text, alias)
                        } catch (_: IllegalArgumentException) {
                            false
                        }
                    }) { Text("保存") }
                }
                saved?.let { ok ->
                    Text(if (ok) "命名设置已保存。" else "保存失败，请检查设置后重试。",
                        style = type.bodySmall, color = if (ok) colors.primary else colors.error)
                }
            }
        }
    }
}
