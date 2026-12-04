@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SharedArchivesDialog(model: CareViewModel, close: () -> Unit) {
    val repository = model.sharedArchives
    val scope = rememberCoroutineScope()
    var archives by remember { mutableStateOf<List<SharedArchiveInfo>?>(null) }
    var opened by remember { mutableStateOf<OpenSharedArchive?>(null) }
    var online by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<SharedArchiveInfo?>(null) }
    var editingExport by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var source by remember { mutableStateOf<Uri?>(null) }
    var secret by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(repository) {
        try {
            archives = repository.list()
            name = repository.senderName()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "暂时无法读取异地档案。"
        }
    }

    fun clearPasswords() {
        secret = ""
        confirmation = ""
    }

    fun operate(fallback: String, task: suspend () -> Unit) {
        if (busy) return
        error = null
        message = null
        busy = true
        scope.launch {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                error = invalid.message ?: fallback
            } catch (_: Exception) {
                error = fallback
            } finally {
                busy = false
            }
        }
    }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            clearPasswords()
            error = null
            message = null
            source = uri
        }
    }
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!model.isAdmin || secret.length < MIN_SHARED_PASSWORD_LENGTH || secret != confirmation) {
            clearPasswords()
            error = "请重新验证管理员身份或填写共享口令，再导出档案。"
            return@rememberLauncherForActivityResult
        }
        val password = secret.toCharArray()
        val sender = name
        clearPasswords()
        operate("导出失败，请检查文件位置和可用存储。") {
            try {
                model.exportSharedArchive(uri, sender, password)
                editingExport = false
                message = "已导出加密备份。请把文件和共享口令分别交给接收人。"
            } finally {
                password.fill('\u0000')
            }
        }
    }

    opened?.let { archive ->
        SharedArchiveViewer(archive) { opened = null }
        return
    }
    if (online) {
        OnlineArchivesDialog(model, close = {
            online = false
            operate("暂时无法读取异地档案。") { archives = repository.list() }
        }, openArchive = { opened = it })
        return
    }

    CareDialog("异地档案", { if (!busy) close() }) {
        if (editingExport && model.isAdmin) {
            Title("导出我的档案")
            Body("文件包含完整的用药和就医记录、照片和录音。接收人需要共享口令才能查看。")
            Field("共享档案名称", name, { if (it.length <= 60) name = it })
            ArchivePasswordField("共享口令（至少 12 位）", secret, { secret = it }, enabled = !busy)
            ArchivePasswordField("再次输入共享口令", confirmation, { confirmation = it }, enabled = !busy)
            if (confirmation.isNotEmpty() && secret != confirmation) Body("两次输入的共享口令不一致。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { createDocument.launch("MedicineCare-${java.time.LocalDate.now()}.mcare") },
                    enabled = !busy && name.isNotBlank() && secret.length >= MIN_SHARED_PASSWORD_LENGTH && secret == confirmation,
                ) { Text("保存加密备份") }
                TextButton(onClick = { clearPasswords(); editingExport = false; error = null }, enabled = !busy) { Text("返回档案列表") }
            }
        } else if (source != null) {
            Title("解密共享备份")
            Body("请使用导出方提供的共享口令。")
            ArchivePasswordField("共享口令", secret, { secret = it }, enabled = !busy)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val uri = requireNotNull(source)
                    val password = secret.toCharArray()
                    clearPasswords()
                    operate("无法读取共享备份。") {
                        try {
                            val result = repository.import(uri, password)
                            archives = repository.list()
                            source = null
                            message = when (result) {
                                ArchiveImportResult.ADDED -> "已添加只读档案。"
                                ArchiveImportResult.UPDATED -> "已更新异地档案。"
                                ArchiveImportResult.ALREADY_CURRENT -> "已保存这一版本的档案。"
                            }
                        } finally {
                            password.fill('\u0000')
                        }
                    }
                }, enabled = !busy && secret.length >= MIN_SHARED_PASSWORD_LENGTH) { Text("解密并导入") }
                TextButton(onClick = { source = null; clearPasswords(); error = null }, enabled = !busy) { Text("更换文件") }
            }
        } else {
            Body("导入他人分享的加密备份，查看备份时的记录。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { online = true }, enabled = !busy) { Text("联网共享") }
                Button(onClick = { openDocument.launch(arrayOf("*/*")) }, enabled = !busy) { Text("导入加密备份") }
                if (model.isAdmin) {
                    OutlinedButton(onClick = {
                        clearPasswords()
                        error = null
                        message = null
                        editingExport = true
                    }, enabled = !busy) { Text("导出我的档案") }
                }
            }
            if (archives?.isEmpty() == true) Body("暂无异地档案")
            archives.orEmpty().forEach { archive ->
                key(archive.sourceId) {
                    Panel {
                        Title(archive.displayName)
                        Body("数据截至 ${archive.timeLabel()}（备份时区）")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                operate("暂时无法打开这份档案。") { opened = repository.open(archive.sourceId) }
                            }, enabled = !busy) { Text("查看档案") }
                            TextButton(onClick = { removing = archive }, enabled = !busy) { Text("移除本机副本") }
                        }
                    }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Body(it) }
        Failure(error)
    }
    removing?.let { archive ->
        CareDialog("移除本机副本", { removing = null }, confirmLabel = "确认移除", confirm = {
            removing = null
            operate("暂时无法移除这份档案。") {
                repository.remove(archive.sourceId)
                archives = repository.list()
                message = "已移除本机副本。"
            }
        }) { Body("移除「${archive.displayName}」在这台手机上的只读副本。") }
    }
}

@Composable
private fun ArchivePasswordField(label: String, value: String, update: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= MAX_SHARED_PASSWORD_LENGTH) update(it) },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

@Composable
private fun SharedArchiveViewer(archive: OpenSharedArchive, close: () -> Unit) {
    val state = archive.state
    var page by rememberSaveable { mutableStateOf("日志") }
    var detail by remember { mutableStateOf<Sheet?>(null) }
    val show: (Sheet) -> Unit = { detail = it }
    val dismissDetail: () -> Unit = { detail = null }

    CompositionLocalProvider(LocalArchiveAttachments provides archive.attachments) {
        CareDialog(archive.info.displayName, close) {
            Status("只读档案")
            Body("数据截至 ${archive.info.timeLabel()}（备份时区）")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("日志", "库存", "就医安排").forEach { title ->
                    FilterChip(
                        selected = page == title, onClick = { page = title },
                        modifier = Modifier.testTag("archive-page-$title"),
                        label = { Text(title) },
                    )
                }
            }
            when (page) {
                "日志" -> CareLogPage(state, isAdmin = false, show = show, showTitle = false)
                "库存" -> {
                    InventoryPage(state, archive.info.backupTime().toLocalDate(), isAdmin = false, show = show)
                    val archived = state.medicines.filter { it.archived }
                    if (archived.isNotEmpty()) Section("历史药品")
                    archived.forEach { item ->
                        TextButton(onClick = { show(Sheet.MedicineDetail(item.id, readOnly = true)) }) { Text(item.name) }
                    }
                }
                else -> {
                    if (state.events.isEmpty()) Body("暂无就医安排")
                    state.events.sortedByDescending { it.at }.forEach { EventCard(it, show) }
                }
            }
        }
        key(detail) {
            when (val item = detail) {
                is Sheet.MedicineDetail -> MedicineDetail(state, item.id, dismissDetail, show, readOnly = true)
                is Sheet.VisitDetail -> state.visits.firstOrNull { it.id == item.id }?.let {
                    VisitRecordDetail(it, dismissDetail, show)
                }
                is Sheet.PickupDetail -> state.pickups.firstOrNull { it.id == item.id }?.let {
                    PickupRecordDetail(it, state, dismissDetail, show)
                }
                is Sheet.SymptomDetail -> state.symptoms.firstOrNull { it.id == item.id }?.let {
                    SymptomRecordDetail(it, dismissDetail, show)
                }
                is Sheet.EventForm -> item.item?.let { EventRecordDetail(it, dismissDetail) }
                else -> Unit
            }
        }
    }
}
