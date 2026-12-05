@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

@Composable
internal fun MedicationAlarmSettings(
    state: CareState,
    resumeCount: Int,
    hasNotificationPermission: Boolean,
    model: CareViewModel,
    notify: (String) -> Unit,
) {
    val context = LocalContext.current
    var alarm by remember { mutableStateOf(AlarmPreferences.read(context)) }
    val activeAlarm by MedicationAlarm.active.collectAsState()
    val fullScreen = remember(resumeCount) { AlarmPreferences.canShowOnLockScreen(context) }
    val chooseSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.runAdminOperation {
            AlarmPreferences.chooseSound(context, uri)
            alarm = AlarmPreferences.read(context)
            notify("闹钟铃声已更新")
        }
    }

    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Title("服药闹钟")
            Switch(checked = alarm.enabled, onCheckedChange = { enabled ->
                model.runAdminOperation {
                    AlarmPreferences.enable(context, enabled)
                    alarm = AlarmPreferences.read(context)
                    model.refreshReminders()
                }
            })
        }
        if (!state.remindersEnabled) Body("系统提醒已关闭，服药计划暂时不会触发闹钟。")
        Row(Modifier.fillMaxWidth().toggleable(
            value = alarm.confirmOnDismiss,
            role = Role.Checkbox,
            onValueChange = { enabled ->
                model.runAdminOperation {
                    AlarmPreferences.setConfirmOnDismiss(context, enabled)
                    alarm = AlarmPreferences.read(context)
                }
            },
        ).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Checkbox(checked = alarm.confirmOnDismiss, onCheckedChange = null)
            Text("关闭服药闹钟时确认服药")
        }
        Body(if (alarm.confirmOnDismiss) "点「关闭并确认服药」会按本次响铃的计划剂量记录并扣减库存。"
            else "关闭闹钟后，请手动确认服药。")
        Body("铃声 · ${alarm.soundName ?: "系统默认闹钟铃声"}")
        Body(
            when {
                !hasNotificationPermission -> "需要开启通知，才能显示锁屏闹钟界面。"
                fullScreen -> "已允许锁屏全屏提醒。"
                else -> "全屏提醒未开启。目前到点可响铃并显示通知。"
            },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { chooseSound.launch(arrayOf("audio/*")) }) { Text("选择本地铃声") }
            if (alarm.soundName != null) {
                TextButton(onClick = {
                    model.runAdminOperation {
                        AlarmPreferences.resetSound(context)
                        alarm = AlarmPreferences.read(context)
                    }
                }) { Text("恢复默认铃声") }
            }
            TextButton(onClick = {
                if (!MedicationAlarm.start(context, AlarmSession("正在测试铃声", privateDetails = false, test = true))) {
                    notify("无法启动闹钟，请检查系统权限后重试。")
                }
            }, enabled = activeAlarm == null) { Text("试响 15 秒") }
            activeAlarm?.takeIf { it.test }?.let { trial ->
                TextButton(onClick = { MedicationAlarm.stop(context, trial.token) }) { Text("停止试响") }
            }
            if (!fullScreen && Build.VERSION.SDK_INT >= 34) {
                TextButton(onClick = {
                    val settings = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        "package:${context.packageName}".toUri())
                    if (runCatching { context.startActivity(settings) }.isFailure) {
                        notify("请在手机设置中允许用药管家显示全屏提醒。")
                    }
                }) { Text("开启全屏提醒") }
            }
        }
    }
}

@Composable
internal fun AutomaticBackupSettings(model: CareViewModel, notify: (String) -> Unit, restore: (Uri) -> Unit) {
    val context = LocalContext.current
    val config by observeBackupSettings(context, AutoBackup::config)
    val status by observeBackupSettings(context, AutoBackup::status)
    var keepDays by rememberSaveable(config.keepDays) { mutableStateOf(config.keepDays.toString()) }
    var error by rememberSaveable { mutableStateOf(false) }
    var archiveTree by remember { mutableStateOf<Uri?>(null) }
    var archives by remember { mutableStateOf(emptyList<AutoBackupArchive>()) }
    var deleting by remember { mutableStateOf<AutoBackupArchive?>(null) }
    var pickedForDeletion by remember { mutableStateOf<PickedBackup?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.runAdminOperation { AutoBackup.selectFolder(context, uri) }
    }
    val browsePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.runAdminOperation {
            archives = AutoBackup.archivesIn(context, uri)
            archiveTree = uri
        }
    }
    val deletePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) result.data?.data?.let { uri ->
            model.runAdminOperation { pickedForDeletion = AutoBackup.inspectPickedBackup(context, uri) }
        }
    }

    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Title("自动备份")
            Switch(checked = config.enabled, onCheckedChange = { enabled ->
                if (enabled && config.folder == null) notify("请先选择自动备份文件夹。")
                else model.runAdminOperation { AutoBackup.update(context, AutoBackup.config(context).copy(enabled = enabled)) }
            })
        }
        Body(config.folderName ?: "尚未选择文件夹")
        TextButton(onClick = { picker.launch(config.folder?.toUri()) }) {
            Text(if (config.folder == null) "选择文件夹" else "更换文件夹")
        }
        Title("备份频率")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BackupInterval.entries.forEach { interval ->
                FilterChip(
                    selected = interval == config.interval,
                    onClick = { model.runAdminOperation { AutoBackup.update(context, AutoBackup.config(context).copy(interval = interval)) } },
                    label = { Text(interval.label) },
                )
            }
        }
        Field("保留天数", keepDays, { keepDays = it; error = false }, number = true,
            supporting = if (error) "请输入 1 到 365 天" else "保存最近 ${config.keepDays} 个自然日的自动备份")
        if (keepDays != config.keepDays.toString()) {
            TextButton(onClick = {
                val days = keepDays.trim().toIntOrNull()
                if (days == null || days !in 1..365) error = true
                else model.runAdminOperation { AutoBackup.update(context, AutoBackup.config(context).copy(keepDays = days)) }
            }) { Text("保存保留天数") }
        }
        if (config.folder != null) {
            Body(status.lastBackup?.let { "最近备份 · $it" } ?: "此目录暂无备份记录")
            if (status.lastBackup != null) Body("本应用在此目录保留了 ${status.fileCount} 个自动备份")
            status.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = config.enabled, onClick = {
                    model.runAdminOperation { AutoBackup.runNow(context); notify("已请求立即备份") }
                }) { Text("立即备份") }
                TextButton(onClick = {
                    val tree = config.folder?.toUri() ?: return@TextButton
                    model.runAdminOperation {
                        archives = AutoBackup.archivesIn(context, tree)
                        archiveTree = tree
                    }
                }) { Text("查看自动备份") }
            }
        }
        TextButton(onClick = { browsePicker.launch(config.folder?.toUri()) }) { Text("查看其他备份目录") }
        TextButton(onClick = {
            deletePicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            })
        }) { Text("选取备份包删除") }
    }
    archiveTree?.let { tree ->
        CareDialog("自动备份文件", { archiveTree = null }) {
            if (archives.isEmpty()) Body("此文件夹还没有自动备份")
            archives.forEach { item ->
                Panel {
                    Title(item.displayName.substringAfter("MedicineCare-auto-").substringAfter("-"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            archiveTree = null
                            restore(item.uri)
                        }) { Text("恢复此备份") }
                        TextButton(onClick = { deleting = item }) { Text("删除此备份") }
                    }
                }
            }
            if (archives.isNotEmpty()) TextButton(onClick = {
                model.runAdminOperation { archives = AutoBackup.archivesIn(context, tree) }
            }) { Text("刷新列表") }
        }
        deleting?.let { item ->
            val name = item.displayName.substringAfter("MedicineCare-auto-").substringAfter("-")
            PermanentChangeDialog(model, "删除备份包", "将从文件夹永久删除备份 $name。",
                close = { deleting = null }, completed = {
                    deleting = null
                    notify("备份包已删除")
                }) { authorize ->
                archives = AutoBackup.deleteArchive(context, tree, item.uri, authorize)
            }
        }
    }
    pickedForDeletion?.let { file ->
        PermanentChangeDialog(model, "删除备份包", "将永久删除「${file.displayName}」。",
            close = { pickedForDeletion = null }, completed = {
                pickedForDeletion = null
                notify("备份包已删除")
            }) { authorize -> AutoBackup.deletePickedBackup(context, file, authorize) }
    }
}

@Composable
private fun <T> observeBackupSettings(context: Context, read: (Context) -> T): State<T> {
    val value = remember { mutableStateOf(read(context)) }
    DisposableEffect(context) {
        val prefs = AutoBackup.preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> value.value = read(context) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        value.value = read(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}
