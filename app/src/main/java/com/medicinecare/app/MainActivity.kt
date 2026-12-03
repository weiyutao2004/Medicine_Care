@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime

class MainActivity : ComponentActivity() {
    private val model: CareViewModel by lazy {
        androidx.lifecycle.ViewModelProvider(this)[CareViewModel::class.java]
    }
    private var resumeCount by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model.openReminder(intent)
        AutoBackup.resume(this)
        setContent { MaterialTheme(colorScheme = careColors) { CareApp(model, resumeCount) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        model.openReminder(intent)
    }

    override fun onResume() {
        super.onResume()
        resumeCount += 1
        model.refreshReminders()
    }

}

internal class CareViewModel(private val application: Application) : AndroidViewModel(application) {
    private val store = CareStore.get(application)
    val state = store.state
    var sheet by mutableStateOf<Sheet?>(null)
    var tab by mutableStateOf(Tab.TODAY)
    var deviceUnlocked by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
        private set
    var pendingReminder by mutableStateOf<Pair<String, String>?>(null)
        private set

    init { load() }

    fun load() = runOperation { store.load() }

    fun clearError() { error = null }

    fun update(transform: (CareState) -> CareState) { save(transform) {} }

    fun save(transform: (CareState) -> CareState, completed: () -> Unit) = runOperation {
        store.update(transform)
        completed()
    }

    fun runOperation(task: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                error = invalid.message ?: "请检查填写的数据。"
            } catch (failure: Exception) {
                android.util.Log.e("MedicineCare", "Operation failed", failure)
                error = "操作未完成，请检查文件或设备存储后重试。"
            }
        }
    }

    fun refreshReminders() = runOperation { store.refreshReminders() }

    fun exportBackup(uri: android.net.Uri, completed: () -> Unit) = runOperation {
        store.exportBackup(uri)
        completed()
    }

    fun restoreBackup(uri: android.net.Uri, completed: () -> Unit) = runOperation {
        CareBackup.restore(application, uri, store)
        sheet = null
        completed()
    }

    fun openReminder(intent: Intent) {
        val kind = intent.getStringExtra(ReminderScheduler.EXTRA_KIND) ?: return
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID) ?: return
        pendingReminder = kind to id
    }

    fun routeReminder(state: CareState) {
        val (kind, id) = pendingReminder ?: return
        pendingReminder = null
        when (kind) {
            ReminderKind.DOSE.name -> {
                tab = Tab.TODAY
                val day = id.split('/').getOrNull(2)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val task = state.doses[id]?.task ?: day?.let { date -> state.tasksOn(date).firstOrNull { it.id == id } }
                if (task != null) sheet = Sheet.DoseForm(task.medicineId, task)
            }
            ReminderKind.EVENT.name -> {
                tab = Tab.CARE
                state.events.firstOrNull { it.id == id }?.let { sheet = Sheet.EventForm(it.kind, it) }
            }
            ReminderKind.LOW_STOCK.name -> {
                tab = Tab.MEDICINES
                if (state.medicines.any { it.id == id }) sheet = Sheet.MedicineDetail(id)
            }
        }
    }
}

internal val evergreen = Color(0xFF286A56)
internal val forest = Color(0xFF163C32)
internal val paper = Color(0xFFF7F8F3)
internal val muted = Color(0xFF546760)
internal val cream = Color(0xFFFFF2DC)
internal val amber = Color(0xFF81511D)
internal val careColors = lightColorScheme(
    primary = evergreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEEE5),
    onPrimaryContainer = forest,
    secondary = muted,
    background = paper,
    onBackground = forest,
    surface = Color.White,
    onSurface = forest,
    onSurfaceVariant = muted,
    outline = Color(0xFF748880),
)
internal enum class Tab(val title: String, val icon: ImageVector) {
    TODAY("今天", Icons.Default.Home),
    MEDICINES("药品", Icons.Default.Favorite),
    CARE("就医", Icons.Default.DateRange),
    SETTINGS("设置", Icons.Default.Settings),
}

internal sealed interface Sheet {
    data class MedicineForm(val item: Medicine? = null) : Sheet
    data class MedicineDetail(val id: String) : Sheet
    data class DoseForm(val medicineId: String, val task: DoseTask? = null) : Sheet
    data class Inventory(val medicineId: String) : Sheet
    data class VisitForm(val item: Visit? = null, val event: CareEvent? = null) : Sheet
    data class VisitDetail(val id: String) : Sheet
    data class PickupForm(val medicineId: String? = null, val event: CareEvent? = null) : Sheet
    data class EventForm(val kind: EventKind, val item: CareEvent? = null, val suggestedTitle: String = "") : Sheet
    data class AttachmentPreview(val item: Attachment, val visitId: String) : Sheet
}

@Composable
internal fun CareApp(model: CareViewModel = viewModel(), resumeCount: Int = 0) {
    val state by model.state.collectAsStateWithLifecycle()
    val current = state
    if (current == null) {
        Box(Modifier.fillMaxSize().background(paper), contentAlignment = Alignment.Center) {
            if (model.error == null) CircularProgressIndicator()
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("无法读取本机记录")
                Button(onClick = { model.clearError(); model.load() }) { Text("重新读取") }
            }
        }
        return
    }
    val window = androidx.activity.compose.LocalActivity.current?.window
    SideEffect {
        val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (current.deviceLockEnabled) window?.addFlags(flag) else window?.clearFlags(flag)
    }
    if (current.deviceLockEnabled && !model.deviceUnlocked) {
        DeviceUnlockScreen { model.deviceUnlocked = true }
        return
    }
    LaunchedEffect(model.pendingReminder, current) { model.routeReminder(current) }
    CarePages(model, current, resumeCount)
}

@Composable
private fun CarePages(model: CareViewModel, state: CareState, resumeCount: Int) {
    val tab = model.tab
    val now by produceState(initialValue = LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(15_000)
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notify: (String) -> Unit = { message -> scope.launch { snackbar.showSnackbar(message) } }
    val show: (Sheet) -> Unit = { model.sheet = it }
    val close: () -> Unit = { model.sheet = null }
    val update: ((CareState) -> CareState) -> Unit = model::update

    LaunchedEffect(model.error) {
        val error = model.error ?: return@LaunchedEffect
        snackbar.showSnackbar(error)
        model.clearError()
    }

    Column(Modifier.fillMaxSize().background(paper).windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    )) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(tab) {
                Column(
                    Modifier.fillMaxSize().testTag("page-${tab.name}")
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (tab) {
                        Tab.TODAY -> TodayPage(state, now, show, update)
                        Tab.MEDICINES -> MedicinesPage(state, show)
                        Tab.CARE -> CarePage(state, show)
                        Tab.SETTINGS -> SettingsPage(state, resumeCount, model, notify)
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        NavigationBar(containerColor = Color.White) {
            Tab.entries.forEach { item ->
                NavigationBarItem(
                    selected = tab == item,
                    onClick = {
                        if (item != model.tab) model.sheet = null
                        model.tab = item
                    },
                    icon = { Icon(item.icon, contentDescription = null) },
                    label = { Text(item.title) },
                    modifier = Modifier.testTag("tab-${item.name}"),
                )
            }
        }
    }

    key(model.sheet) {
        when (val open = model.sheet) {
            null -> Unit
            is Sheet.MedicineForm -> MedicineEditor(open.item, close) { medicine, initialStock ->
                model.save({ previous ->
                    val saved = previous.saveMedicine(medicine)
                    if (initialStock == null) saved else saved.countStock(medicine.id, initialStock, LocalDateTime.now())
                }) { if (model.sheet == open) show(Sheet.MedicineDetail(medicine.id)) }
            }
            is Sheet.MedicineDetail -> if (state.medicines.any { it.id == open.id }) {
                MedicineDetail(state, open.id, close, show, update, notify)
            } else Unit
            is Sheet.Inventory -> InventoryEditor(state.medicine(open.medicineId), close) { amount ->
                model.save({ it.countStock(open.medicineId, amount, LocalDateTime.now()) }) {
                    show(Sheet.MedicineDetail(open.medicineId))
                }
            }
            is Sheet.DoseForm -> DoseEditor(state, open, close) { task, amount, actual, edit ->
                val instant = LocalDateTime.now()
                val transform: (CareState) -> CareState = { it.take(task, amount, actual, instant, edit, manual = open.task == null) }
                transform(state)
                model.save(transform) {
                    if (model.sheet == open) close()
                    notify(if (edit) "已更新服药记录" else "已记录服药")
                }
            }
            is Sheet.VisitForm -> VisitEditor(open.item, open.event, close) { visit ->
                model.save({ previous ->
                    val saved = previous.saveVisit(visit)
                    if (open.event == null) saved else saved.saveEvent(open.event.copy(status = EventStatus.COMPLETED))
                }) { if (model.sheet == open) show(Sheet.VisitDetail(visit.id)) }
            }
            is Sheet.VisitDetail -> state.visits.firstOrNull { it.id == open.id }?.let {
                VisitDetail(it, close, show, update)
            }
            is Sheet.PickupForm -> PickupEditor(state.medicines, open, close) { pickup ->
                model.save({ previous ->
                    val saved = previous.receive(pickup, LocalDateTime.now())
                    if (open.event == null) saved else saved.saveEvent(open.event.copy(status = EventStatus.COMPLETED))
                }) {
                    if (model.sheet == open) close()
                    notify("配药记录已保存，库存已更新")
                }
            }
            is Sheet.EventForm -> EventEditor(open.kind, open.item, open.suggestedTitle, close, show, update)
            is Sheet.AttachmentPreview -> AttachmentDialog(open.item) { show(Sheet.VisitDetail(open.visitId)) }
        }
    }
}

@Composable
internal fun PageHeader(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = muted)
    }
}

@Composable
internal fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 5.dp),
    )
}

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(), color = color, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun Status(text: String, color: Color = careColors.primaryContainer, ink: Color = forest) {
    Text(
        text,
        color = ink,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(color, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
internal fun Body(text: String, color: Color = muted) {
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun Title(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun TodayPage(
    state: CareState,
    now: LocalDateTime,
    show: (Sheet) -> Unit,
    update: ((CareState) -> CareState) -> Unit,
) {
    val weekdays = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
    PageHeader("今天", "${now.toLocalDate().format(dateLabel)} · ${weekdays[now.dayOfWeek.value - 1]}")
    val dayTasks = state.tasksOn(now.toLocalDate())
        .filter { state.doses[it.id]?.manual != true }
    val outstanding = state.doses.values.filter {
        it.status == DoseStatus.SNOOZED && it.task.scheduled.toLocalDate() < now.toLocalDate()
    }.map { it.task }
    val tasks = (outstanding + dayTasks).sortedBy { state.doses[it.id]?.snoozedUntil ?: it.scheduled }
    val done = dayTasks.count { state.doses[it.id]?.status == DoseStatus.TAKEN }
    val next = state.nextTask(now)

    Panel(color = forest) {
        Text("下一次服药", color = Color(0xFFBFDED0), style = MaterialTheme.typography.labelLarge)
        if (next == null) {
            Text("暂无待提醒计划", color = Color.White, style = MaterialTheme.typography.headlineSmall)
        } else {
            val (task, at) = next
            val medicine = state.medicine(task.medicineId)
            Text(
                if (at.toLocalDate() == now.toLocalDate()) at.toLocalTime().format(hourMinute) else at.readable(),
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text("${medicine.name} · ${task.amount.doseLabel()} ${medicine.unit}", color = Color.White)
        }
        if (dayTasks.isNotEmpty()) {
            LinearProgressIndicator(
                progress = { done.toFloat() / dayTasks.size },
                modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                color = Color(0xFF9BD5BA),
                trackColor = Color(0xFF3D6B5E),
            )
            Text("今日已服用 $done / ${dayTasks.size} 次", color = Color(0xFFBFDED0))
        }
    }

    Section("服药任务")
    if (tasks.isEmpty()) {
        Panel {
            Body("今天没有安排服药")
            TextButton(onClick = { show(Sheet.MedicineForm()) }) { Text("添加药品") }
        }
    }
    tasks.forEach { task ->
        val record = state.doses[task.id]
        val medicine = state.medicine(task.medicineId)
        val waiting = (record?.snoozedUntil ?: task.scheduled) <= now
        val status = when {
            record?.status == DoseStatus.TAKEN -> "已服用"
            record?.status == DoseStatus.SKIPPED -> "已跳过"
            record?.status == DoseStatus.SNOOZED && !waiting -> "已延后"
            waiting -> "待确认"
            else -> "待服用"
        }
        Panel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Title(medicine.name)
                    Body("${task.scheduled.toLocalTime().format(hourMinute)} · ${task.amount.doseLabel()} ${medicine.unit}")
                }
                Status(status, if (waiting && record?.status !in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED)) cream
                    else careColors.primaryContainer)
            }
            record?.actual?.let { Body("实际服用 ${it.readable()} · ${record.amount?.doseLabel()} ${medicine.unit}") }
            record?.snoozedUntil?.let { Body("延后至 ${it.readable()}") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                when (record?.status) {
                    DoseStatus.TAKEN -> {
                        TextButton(onClick = { show(Sheet.DoseForm(task.medicineId, task)) }) { Text("修改记录") }
                        TextButton(onClick = { update { it.undo(task.id, LocalDateTime.now()) } }) { Text("撤销") }
                    }
                    DoseStatus.SKIPPED -> {
                        TextButton(onClick = { show(Sheet.DoseForm(task.medicineId, task)) }) { Text("补记服药") }
                        TextButton(onClick = { update { it.undo(task.id, LocalDateTime.now()) } }) { Text("撤销跳过") }
                    }
                    else -> {
                        Button(onClick = { show(Sheet.DoseForm(task.medicineId, task)) }) { Text("已服用") }
                        TextButton(onClick = { update { it.snooze(task, LocalDateTime.now()) } }) { Text("稍后提醒") }
                        TextButton(onClick = { update { it.skip(task) } }) { Text("跳过") }
                    }
                }
            }
        }
    }

    Section("低库存与就医提醒")
    state.lowStock.forEach { medicine ->
        Panel(color = cream) {
            Title("${medicine.name}库存偏低")
            Body("${medicine.stockLabel()} · 阈值 ${medicine.threshold?.label()} ${medicine.unit}", amber)
            TextButton(onClick = { show(Sheet.MedicineDetail(medicine.id)) }) { Text("查看药品") }
        }
    }
    val nextEvents = state.events.filterNot { it.finished }.sortedBy { it.at }.take(3)
    if (state.lowStock.isEmpty() && nextEvents.isEmpty()) Panel { Body("暂无低库存或就医事项") }
    nextEvents.forEach { EventCard(it, show) }
}
