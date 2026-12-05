@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.Writer
import java.time.LocalDate
import java.time.LocalDateTime

internal enum class LogKind(val title: String) {
    DOSES("服药"), VISITS("就诊"), PICKUPS("配药"), SYMPTOMS("病情"), PREPARATION("分药"), STOCK("库存"), ADMIN("管理")
}

internal data class LogItem(
    val at: LocalDateTime,
    val kind: LogKind,
    val title: String,
    val detail: String,
    val medicineIds: Set<String> = emptySet(),
    val destination: Sheet? = null,
    val dose: DoseRecord? = null,
    val target: LogTarget? = null,
)

internal fun CareState.logItems(): List<LogItem> = buildList {
    val byId = medicines.associateBy { it.id }
    doses.values.forEach { record ->
        val medicine = byId.getValue(record.task.medicineId)
        val amount = record.amount?.let { " · ${it.doseLabel()} ${medicine.unit}" }.orEmpty()
        add(LogItem(record.actual ?: record.task.scheduled, LogKind.DOSES, medicine.name,
            "${record.status.label}$amount", setOf(medicine.id), Sheet.MedicineDetail(medicine.id), record, LogTarget(LogKind.DOSES, record.task.id)))
    }
    visits.forEach {
        add(LogItem(it.date.atStartOfDay(), LogKind.VISITS, it.hospital,
            listOf(it.department, it.notes).filter(String::isNotBlank).joinToString(" · "), destination = Sheet.VisitDetail(it.id),
            target = LogTarget(LogKind.VISITS, it.id)))
    }
    pickups.forEach {
        val time = it.createdAt?.takeIf { created -> created.toLocalDate() == it.date } ?: it.date.atStartOfDay()
        add(LogItem(time, LogKind.PICKUPS, it.location, "${it.lines.size} 种药品",
            it.lines.mapTo(hashSetOf()) { line -> line.medicineId }, Sheet.PickupDetail(it.id),
            target = LogTarget(LogKind.PICKUPS, it.id)))
    }
    symptoms.forEach {
        add(LogItem(it.at, LogKind.SYMPTOMS, "病情记录", it.notes.ifBlank { "${it.attachments.size} 个附件" },
            destination = Sheet.SymptomDetail(it.id), target = LogTarget(LogKind.SYMPTOMS, it.id)))
    }
    preparations.forEach { record ->
        val detail = listOfNotNull(record.days?.let { "分了 $it 天的药" }, record.notes.takeIf(String::isNotBlank),
            record.attachments.size.takeIf { it > 0 }?.let { "$it 张照片" }).joinToString(" · ")
        add(LogItem(record.at, LogKind.PREPARATION, "分药记录", detail,
            destination = Sheet.PreparationDetail(record.id), target = LogTarget(LogKind.PREPARATION, record.id)))
    }
    stockChanges.forEach {
        val medicine = byId.getValue(it.medicineId)
        add(LogItem(it.time, LogKind.STOCK, "${medicine.name} · ${it.reason}",
            "变动 ${it.delta.label()} ${medicine.unit} · 结余 ${it.balance.label()} ${medicine.unit}",
            setOf(medicine.id), Sheet.MedicineDetail(medicine.id), target = LogTarget(LogKind.STOCK, it.id)))
    }
    managementChanges.forEach {
        add(LogItem(it.at, LogKind.ADMIN, it.action, it.detail, target = LogTarget(LogKind.ADMIN, it.id)))
    }
}.sortedByDescending { it.at }

internal fun List<LogItem>.filterLogs(
    kind: LogKind?,
    medicineId: String?,
    from: LocalDate?,
    through: LocalDate?,
): List<LogItem> = filter { item ->
    val date = item.at.toLocalDate()
    (kind == null || item.kind == kind) && (medicineId == null || medicineId in item.medicineIds) &&
        (from == null || date >= from) && (through == null || date <= through)
}

@Composable
internal fun LogKindChips(kind: LogKind?, select: (LogKind?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = kind == null, onClick = { select(null) }, label = { Text("全部") })
        LogKind.entries.forEach { item ->
            FilterChip(selected = kind == item, onClick = { select(item) }, label = { Text(item.title) })
        }
    }
}

@Composable
internal fun LogEntries(
    items: List<LogItem>,
    isAdmin: Boolean,
    show: (Sheet) -> Unit,
    actions: @Composable (LogItem) -> Unit = {},
) {
    var limit by rememberSaveable(items) { mutableIntStateOf(30) }
    if (items.isEmpty()) Panel { Body("暂无记录") }
    items.take(limit).forEach { item ->
        Panel {
            val time = if (item.kind in setOf(LogKind.VISITS, LogKind.PICKUPS)) "" else " ${item.at.toLocalTime().format(hourMinute)}"
            Body("${item.kind.title} · ${item.at.toLocalDate()}$time")
            Title(item.title)
            if (item.detail.isNotBlank()) Body(item.detail)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item.destination?.let { TextButton(onClick = { show(it) }) { Text("查看详情") } }
                actions(item)
                if (isAdmin && item.dose?.status == DoseStatus.TAKEN) {
                    TextButton(onClick = { show(Sheet.DoseForm(item.dose.task.medicineId, item.dose.task)) }) {
                        Text("更正服药")
                    }
                }
            }
        }
    }
    if (items.size > limit) TextButton(onClick = { limit += 30 }) { Text("查看更多记录") }
}

@Composable
internal fun LogManagementDialog(state: CareState, model: CareViewModel, close: () -> Unit, show: (Sheet) -> Unit) {
    val context = LocalContext.current
    var storage by rememberSaveable { mutableStateOf(false) }
    var fromText by rememberSaveable { mutableStateOf("") }
    var throughText by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<LogKind?>(null) }
    var medicineId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectingMedicine by rememberSaveable { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var selected by remember(fromText, throughText, kind, medicineId) { mutableStateOf<Set<LogTarget>>(emptySet()) }
    var pendingRemoval by remember { mutableStateOf<Set<LogTarget>?>(null) }
    var pendingExport by remember { mutableStateOf<List<LogItem>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val from = parseLogDate(fromText)
    val through = parseLogDate(throughText)
    val issue = when {
        (fromText.isNotBlank() && from == null) || (throughText.isNotBlank() && through == null) ->
            "请用年-月-日填写日期，或留空。"
        from != null && through != null && through < from -> "结束日期须在开始日期当天或之后。"
        else -> null
    }
    val entries = remember(state) { state.logItems() }
    val visible = remember(entries, kind, medicineId, from, through, issue) {
        if (issue == null) entries.filterLogs(kind, medicineId, from, through) else emptyList()
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val export = pendingExport
        pendingExport = null
        if (uri != null && export != null) model.runAdminOperation {
            withContext(Dispatchers.IO) {
                val job = kotlin.coroutines.coroutineContext
                val names = state.medicines.associate { it.id to it.name }
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write("\uFEFF")
                    writeLogCsv(writer, export, names, job::ensureActive)
                }
            }
            message = "已导出 ${export.size} 条日志。"
        }
    }
    CareDialog("日志与存储", close) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !storage, onClick = { storage = false }, label = { Text("筛选与导出") })
            FilterChip(selected = storage, onClick = { storage = true }, label = { Text("存储统计") })
        }
        if (storage) {
            StorageSummary(state)
        } else {
            DateField("开始日期（选填）", fromText) { fromText = it }
            DateField("结束日期（选填）", throughText) { throughText = it }
            val name = state.medicines.firstOrNull { it.id == medicineId }?.name ?: "全部药品"
            OutlinedButton(onClick = { selectingMedicine = true }) { Text("药品 · $name") }
            LogKindChips(kind) { kind = it }
            if (issue != null) {
                Failure(issue)
            } else {
                Body("共 ${visible.size} 条记录")
                Button(onClick = {
                    pendingExport = visible
                    exporter.launch("MedicineCare-Log-${LocalDate.now()}.csv")
                }, enabled = visible.isNotEmpty() && pendingExport == null) { Text("导出当前筛选（CSV）") }
                message?.let { Body(it) }
                val targets = remember(visible) { visible.mapNotNullTo(linkedSetOf(), LogItem::target) }
                val checked = selected intersect targets
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!picking) {
                        OutlinedButton(onClick = { picking = true }, enabled = targets.isNotEmpty()) { Text("批量选择") }
                    } else {
                        TextButton(onClick = { picking = false; selected = emptySet() }) { Text("退出选择") }
                        TextButton(onClick = { selected = targets }, enabled = checked.size < targets.size) {
                            Text("全选当前筛选")
                        }
                        Button(onClick = { pendingRemoval = checked }, enabled = checked.isNotEmpty()) {
                            Text("删除选中（${checked.size}）")
                        }
                    }
                }
                LogEntries(visible, isAdmin = true, show = show) { item ->
                    item.target?.let { target ->
                        if (picking) FilterChip(
                            selected = target in checked,
                            onClick = { selected = if (target in checked) checked - target else checked + target },
                            label = { Text("选择此条") },
                        ) else TextButton(onClick = { pendingRemoval = setOf(target) }) { Text("删除此条") }
                    }
                }
            }
        }
    }
    pendingRemoval?.let { targets ->
        PermanentChangeDialog(model, "删除日志", logRemovalSummary(targets), close = { pendingRemoval = null },
            completed = {
                pendingRemoval = null
                selected = emptySet()
                picking = false
                message = "已删除 ${targets.size} 条记录。"
            }) { authorize ->
            model.applyPermanentChange(authorize, "删除 ${targets.size} 条日志") {
                it.removeLogRecords(targets, LocalDateTime.now())
            }
        }
    }
    if (selectingMedicine) CareDialog("选择药品", { selectingMedicine = false }) {
        TextButton(onClick = { medicineId = null; selectingMedicine = false }) { Text("全部药品") }
        state.medicines.forEach { medicine ->
            TextButton(onClick = { medicineId = medicine.id; selectingMedicine = false }) { Text(medicine.name) }
        }
    }
}

private fun parseLogDate(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

internal fun Writer.writeCsvRow(values: List<String>) {
    append(values.joinToString(",") { value ->
        // Quoted CSV values can still be interpreted as spreadsheet formulas.
        val safe = if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@') ||
            value.firstOrNull() in listOf('\t', '\r', '\n')) "'$value" else value
        "\"${safe.replace("\"", "\"\"")}\""
    }).append("\r\n")
}

internal fun writeLogCsv(writer: Writer, items: List<LogItem>, names: Map<String, String>, checkActive: () -> Unit = {}) {
    writer.writeCsvRow(listOf("时间", "类型", "药品", "名称", "内容"))
    items.forEach { item ->
        checkActive()
        val date = item.at.toLocalDate().toString()
        val time = if (item.kind in setOf(LogKind.VISITS, LogKind.PICKUPS)) date else "$date ${item.at.toLocalTime()}"
        writer.writeCsvRow(listOf(time, item.kind.title, item.medicineIds.mapNotNull(names::get).joinToString("、"), item.title, item.detail))
    }
}

private data class StorageBreakdown(val records: Long, val photos: Long, val audio: Long, val backups: String)

@Composable
private fun StorageSummary(state: CareState) {
    val context = LocalContext.current
    val sizes by produceState<StorageBreakdown?>(null, state) {
        value = withContext(Dispatchers.IO) {
            val database = context.getDatabasePath("medicine-care.db")
            val records = database.length() + File(database.path + "-wal").length()
            fun mediaSize(kind: AttachmentKind): Long = state.attachments().asSequence().filter { it.kind == kind }
                .mapNotNull { it.localFile(context) }.distinct().sumOf { it.length() }
            val backups = try {
                if (AutoBackup.config(context).folder == null) "未选择自动备份目录" else {
                    val files = AutoBackup.archives(context)
                    val knownSizes = files.mapNotNull { it.sizeBytes }
                    val bytes = Formatter.formatFileSize(context, knownSizes.sum())
                    when {
                        knownSizes.size == files.size -> "${files.size} 份 · $bytes"
                        knownSizes.isEmpty() -> "${files.size} 份 · 大小暂不可用"
                        else -> "${files.size} 份 · 已知 $bytes，${files.size - knownSizes.size} 份大小未知"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "暂时无法读取自动备份目录"
            }
            StorageBreakdown(records, mediaSize(AttachmentKind.PHOTO), mediaSize(AttachmentKind.AUDIO), backups)
        }
    }
    val usage = sizes
    if (usage == null) {
        LinearProgressIndicator()
    } else {
        Panel {
            Body("本机记录 · ${Formatter.formatFileSize(context, usage.records)}")
            Body("本机照片 · ${Formatter.formatFileSize(context, usage.photos)}")
            Body("本机录音 · ${Formatter.formatFileSize(context, usage.audio)}")
            Body("自动备份 · ${usage.backups}")
        }
    }
}
