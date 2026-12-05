@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

@Composable
internal fun PreparationPage(
    state: CareState,
    today: LocalDate,
    show: (Sheet) -> Unit,
    model: CareViewModel? = null,
) {
    val tomorrow = today.plusDays(1)
    var input by rememberSaveable(today) { mutableStateOf(tomorrow.toString()) }
    val date = runCatching { LocalDate.parse(input.trim()) }.getOrNull()
    val table = remember(state.medicines, state.doses, date) { date?.let(state::preparationTable) }
    val usage = remember(state.pillBoxes) { state.pillBoxes.flatMap { box -> box.slots.mapNotNull { it.time } }.groupingBy { it }.eachCount() }
    val isAdmin = model?.isAdmin == true

    PageHeader("分药")
    DateField("分药表日期", input) { input = it }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = date == today, onClick = { input = today.toString() }, label = { Text("今天") })
        FilterChip(selected = date == tomorrow, onClick = { input = tomorrow.toString() }, label = { Text("明天") })
    }
    when {
        table == null -> Failure("请输入有效日期。")
        table.rows.isEmpty() -> Panel { Body("这一天没有待分的计划剂量。") }
        else -> PreparationMatrix(table)
    }
    PreparationExport(table?.takeIf { it.rows.isNotEmpty() })
    if (model != null) Button(onClick = { show(Sheet.PreparationForm()) }) { Text("记录分药") }

    Section("药盒")
    if (state.pillBoxes.isEmpty()) Body("尚未设置药盒。")
    if (isAdmin) OutlinedButton(onClick = { show(Sheet.PillBoxForm(date = date ?: tomorrow)) }) { Text("添加药盒") }
    val groups = remember(table) { table?.let { snapshot -> snapshot.times.associateWith(snapshot::groupAt) }.orEmpty() }
    if (groups.keys.any { usage.getOrDefault(it, 0) > 1 }) {
        Failure("同一天的部分服药组合被放进多个格子，请核对。")
    }
    if (state.pillBoxes.isNotEmpty()) {
        val unassigned = groups.keys - usage.keys
        if (unassigned.isNotEmpty()) Body("未分配药盒 · ${unassigned.joinToString("、") { it.format(hourMinute) }}")
    }
    state.pillBoxes.forEach { box ->
        key(box.id) {
            Panel {
                Title(box.name)
                Body("${box.rows} 行 × ${box.columns} 列")
                PillBoxGrid(box.rows, box.columns) { row, column ->
                    val index = row * box.columns + column
                    val time = box.slots.getOrNull(index)?.time
                    val medicines = groups[time].orEmpty()
                    Title(box.slotLabel(index))
                    if (time == null) Body("空格") else {
                        Body(time.format(hourMinute))
                        if (medicines.isEmpty()) Body("当日无待分药品")
                        medicines.forEach { Body(it) }
                    }
                }
                if (model != null && isAdmin) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { show(Sheet.PillBoxForm(box.id, date ?: tomorrow)) }) { Text("编辑药盒") }
                        PermanentChangeButton(model, "删除药盒", "删除药盒",
                            "将删除「${box.name}」的布局。对应参考照片将移到公共参考照片。") { it.removePillBox(box.id) }
                    }
                }
            }
        }
    }

    Section("分药参考照片")
    if (state.preparationPhotos.isEmpty()) Body("暂无参考照片。")
    if (isAdmin) OutlinedButton(onClick = { show(Sheet.PreparationPhotoForm()) }) { Text("添加参考照片") }
    state.preparationPhotos.forEach { photo ->
        key(photo.attachment.id) {
            Panel {
                Title(state.pillBoxes.firstOrNull { it.id == photo.boxId }?.name ?: "公共参考照片")
                AttachmentGallery(listOf(photo.attachment))
                if (model != null && isAdmin) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { show(Sheet.PreparationPhotoForm(photo.attachment.id)) }) { Text("编辑参考照片") }
                        PermanentChangeButton(model, "删除参考照片", "删除参考照片",
                            "将永久删除「${photo.attachment.name}」。") { current ->
                            current.copy(preparationPhotos = current.preparationPhotos.filterNot {
                                it.attachment.id == photo.attachment.id
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreparationMatrix(table: PreparationTable) {
    val height = 55.dp * LocalDensity.current.fontScale.coerceIn(1f, 2.5f)
    Panel {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.width(120.dp)) {
                PreparationCell("药品", height, true)
                table.rows.forEach { PreparationCell("${it.medicine.name}（${it.medicine.unit}）", height, true) }
            }
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                table.times.forEach { time ->
                    Column(Modifier.width(82.dp)) {
                        PreparationCell(time.format(hourMinute), height, true)
                        table.rows.forEach { row -> PreparationCell(row.amounts[time]?.doseLabel() ?: "—", height, false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreparationCell(label: String, height: androidx.compose.ui.unit.Dp, heading: Boolean) {
    Column(Modifier.height(height), verticalArrangement = Arrangement.SpaceBetween) {
        Box(Modifier.weight(1f).fillMaxWidth().background(if (heading) careColors.primaryContainer else MaterialTheme.colorScheme.surface)
            .padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
    }
}

@Composable
private fun PreparationExport(table: PreparationTable?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun runExport(fallback: String, work: suspend () -> String?) {
        busy = true
        message = null
        scope.launch {
            try {
                message = work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = fallback
            } finally {
                busy = false
            }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val filename = pending
        pending = null
        if (filename != null) {
            val snapshot = File(File(context.cacheDir, "preparation-share"), filename)
            runExport("导出失败，请检查保存位置后重试。") {
                withContext(Dispatchers.IO) {
                    try {
                        if (uri != null) snapshot.inputStream().use { input ->
                            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output -> input.copyTo(output) }
                        }
                    } finally {
                        snapshot.delete()
                    }
                }
                if (uri == null) null else "已导出分药表。"
            }
        }
    }
    if (table != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy && pending == null, onClick = {
            runExport("无法创建分药表，请稍后重试。") {
                val snapshot = withContext(Dispatchers.IO) { cachePreparationCsv(context, table) }
                pending = snapshot.name
                try {
                    export.launch("分药表-${table.date}.csv")
                } catch (failure: Exception) {
                    pending = null
                    withContext(Dispatchers.IO) { snapshot.delete() }
                    throw failure
                }
                null
            }
        }) { Text("导出 CSV") }
        OutlinedButton(enabled = !busy && pending == null, onClick = {
            runExport("分享失败，请稍后重试。") {
                val uri = withContext(Dispatchers.IO) {
                    val file = cachePreparationCsv(context, table)
                    FileProvider.getUriForFile(context, "${context.packageName}.preparation-share", file, "分药表-${table.date}.csv")
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(context.contentResolver, "分药表", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "分享分药表"))
                null
            }
        }) { Text("分享分药表") }
    }
    message?.let { Body(it) }
}

private fun cachePreparationCsv(context: Context, table: PreparationTable): File {
    val directory = File(context.cacheDir, "preparation-share").apply { mkdirs() }
    val expiry = System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L
    directory.listFiles().orEmpty().filter { it.lastModified() < expiry }.forEach(File::delete)
    val file = File.createTempFile("preparation-", ".csv", directory)
    try {
        file.bufferedWriter(Charsets.UTF_8).use { it.writePreparationCsv(table) }
        return file
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}

@Composable
private fun PillBoxGrid(rows: Int, columns: Int, cell: @Composable ColumnScope.(Int, Int) -> Unit) {
    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(rows) { row ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(columns) { column ->
                    Surface(Modifier.width(144.dp).fillMaxHeight(), shape = MaterialTheme.shapes.medium, color = careColors.primaryContainer) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            cell(row, column)
                        }
                    }
                }
            }
        }
    }
}

private val pillSlotsSaver = Saver<Map<String, PillBoxSlot>, String>(
    save = { careJson.encodeToString(it) },
    restore = { careJson.decodeFromString(it) },
)

@Composable
internal fun PillBoxEditor(previous: PillBox?, table: PreparationTable, close: () -> Unit, save: (PillBox) -> Unit) {
    val boxId = rememberSaveable { previous?.id ?: id() }
    var name by rememberSaveable { mutableStateOf(previous?.name.orEmpty()) }
    var rowText by rememberSaveable { mutableStateOf((previous?.rows ?: 1).toString()) }
    var columnText by rememberSaveable { mutableStateOf((previous?.columns ?: 3).toString()) }
    var slots by rememberSaveable(stateSaver = pillSlotsSaver) {
        mutableStateOf(previous?.let { box ->
            box.slots.mapIndexed { index, slot -> "${index / box.columns},${index % box.columns}" to slot }.toMap()
        }.orEmpty())
    }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val rows = rowText.trim().toIntOrNull()?.takeIf { it in 1..MAX_PILL_BOX_DIMENSION }
    val columns = columnText.trim().toIntOrNull()?.takeIf { it in 1..MAX_PILL_BOX_DIMENSION }
    val available = name.isNotBlank() && rows != null && columns != null

    val coordinate = editing
    if (coordinate != null) {
        val before = slots[coordinate] ?: PillBoxSlot()
        var label by rememberSaveable(coordinate) { mutableStateOf(before.label) }
        var time by rememberSaveable(coordinate) { mutableStateOf(before.time?.toString()) }
        val choices = (table.times + listOfNotNull(before.time)).distinct().sorted()
        CareDialog("编辑格子", { editing = null }, confirmLabel = "应用格子", confirm = {
            slots = slots + (coordinate to PillBoxSlot(label.trim(), time?.let(LocalTime::parse)))
            editing = null
        }) {
            Field("格子名称（选填）", label, { label = it.take(40) })
            FilterChip(selected = time == null, onClick = { time = null }, label = { Text("空格") })
            if (choices.isEmpty()) Body("选择有用药计划的日期后，即可分配服药组合。")
            choices.forEach { choice ->
                FilterChip(selected = time == choice.toString(), onClick = { time = choice.toString() },
                    label = { Text(choice.format(hourMinute)) })
                val combination = table.groupAt(choice)
                if (combination.isEmpty()) Body("当日无待分药品") else combination.forEach { Body(it) }
            }
        }
        return
    }
    CareDialog(if (previous == null) "添加药盒" else "编辑药盒", close, confirmEnabled = available, confirm = {
        if (rows != null && columns != null) save(PillBox(boxId, name.trim(), rows, columns,
            List(rows * columns) { index -> slots["${index / columns},${index % columns}"] ?: PillBoxSlot() }))
    }) {
        val focus = LocalFocusManager.current
        Field("药盒名称", name, { name = it.take(60) })
        Field("行数", rowText, { rowText = it.take(2) }, number = true)
        Field("列数", columnText, { columnText = it.take(2) }, number = true)
        if (rows == null || columns == null) Failure("行数和列数均可填写 1–$MAX_PILL_BOX_DIMENSION。")
        else {
            if (previous != null && (rows < previous.rows || columns < previous.columns)) {
                Body("保存后，新尺寸以外的格子会被移除。")
            }
            PillBoxGrid(rows, columns) { row, column ->
                val coordinateKey = "$row,$column"
                val slot = slots[coordinateKey]
                val label = slot?.label.orEmpty().ifBlank { "${row + 1} 行 ${column + 1} 列" }
                TextButton(onClick = { focus.clearFocus(); editing = coordinateKey }) { Text(label) }
                Body(slot?.time?.format(hourMinute) ?: "未分配")
                slot?.time?.let(table::groupAt)?.forEach { Body(it) }
            }
        }
    }
}

@Composable
internal fun PreparationPhotoEditor(
    previous: PreparationPhoto?,
    boxes: List<PillBox>,
    close: () -> Unit,
    save: (List<PreparationPhoto>) -> Unit,
) {
    var boxId by rememberSaveable { mutableStateOf(previous?.boxId) }
    val media = rememberMediaDraft(listOfNotNull(previous?.attachment))
    CareDialog(if (previous == null) "添加参考照片" else "编辑参考照片", close,
        confirmEnabled = !media.busy && media.items.isNotEmpty(),
        confirm = { save(media.items.map { PreparationPhoto(it, boxId) }) }) {
        if (boxes.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = boxId == null, onClick = { boxId = null }, label = { Text("公共参考") })
                boxes.forEach { box ->
                    FilterChip(selected = boxId == box.id, onClick = { boxId = box.id }, label = { Text(box.name) })
                }
            }
        }
        MediaFields(media, canRemove = { it.id != previous?.attachment?.id })
    }
}

@Composable
internal fun PreparationRecordEditor(previous: PreparationRecord?, close: () -> Unit, save: (PreparationRecord) -> Unit) {
    val recordId = rememberSaveable { previous?.id ?: id() }
    val media = rememberMediaDraft(previous?.attachments.orEmpty())
    var daysText by rememberSaveable { mutableStateOf(previous?.days?.toString().orEmpty()) }
    var notes by rememberSaveable { mutableStateOf(previous?.notes.orEmpty()) }
    val days = daysText.trim().toIntOrNull()?.takeIf { it > 0 }
    val valid = daysText.isBlank() || days != null
    CareDialog(if (previous == null) "记录分药" else "修改分药记录", close,
        confirmEnabled = !media.busy && valid,
        error = if (valid) null else "天数请填写正整数，或留空。",
        confirm = { save(PreparationRecord(recordId, previous?.at ?: java.time.LocalDateTime.now(), days, notes.trim(), media.items)) }) {
        Field("分了几天的药（选填）", daysText, { daysText = it.take(10) }, number = true)
        Field("备注（选填）", notes, { notes = it.take(2000) }, multiline = true)
        MediaFields(media, canRemove = { attachment -> previous?.attachments.orEmpty().none { it.id == attachment.id } })
    }
}

@Composable
internal fun PreparationRecordDetail(record: PreparationRecord, close: () -> Unit, show: (Sheet) -> Unit, model: CareViewModel? = null) {
    CareDialog("分药记录", close) {
        Body("登记时间 · ${record.at.readable()}")
        record.days?.let { Title("分了 $it 天的药") }
        if (record.notes.isNotBlank()) Body(record.notes)
        AttachmentGallery(record.attachments)
        if (model?.isAdmin == true) {
            TextButton(onClick = { show(Sheet.PreparationForm(record.id)) }) { Text("修改分药记录") }
            record.attachments.forEach { attachment ->
                PermanentChangeButton(model, "删除照片 · ${attachment.name}", "删除分药照片",
                    "将永久删除「${attachment.name}」。") { state ->
                    val current = state.preparations.first { it.id == record.id }
                    state.savePreparation(current.copy(attachments = current.attachments.filterNot { it.id == attachment.id }))
                }
            }
            PermanentRecordButton(model, LogTarget(LogKind.PREPARATION, record.id), "删除分药记录", "删除分药记录", close)
        }
    }
}
