@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.app.Application
import android.app.KeyguardManager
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
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        model.returnToApp()
        resumeCount += 1
        model.refreshReminders()
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.leaveApp()
        super.onStop()
    }
}

internal class CareViewModel(private val application: Application) : AndroidViewModel(application) {
    private val store = CareStore.get(application)
    private val access = AdminAccess(application)
    val sharedArchives = SharedArchiveRepository(application)
    val archiveSync = ArchiveSyncRepository(application)
    val deliveredDoseReminders = DoseReminderDelivery.observe(application)
    private var backgroundAt: Long? = null
    val state = store.state
    var sheet by mutableStateOf<Sheet?>(null)
    var tab by mutableStateOf(Tab.TODAY)
    var isAdmin by mutableStateOf(false)
        private set
    var viewedArchive by mutableStateOf<OpenSharedArchive?>(null)
        private set
    var authenticating by mutableStateOf(false)
        private set
    var authError by mutableStateOf<String?>(null)
        private set
    val adminConfigured get() = access.configured
    var error by mutableStateOf<String?>(null)
        private set
    var pendingReminder by mutableStateOf<Pair<String, String>?>(null)
        private set

    init { load() }
    fun load() = runOperation { store.load(); store.clearOldDrafts() }
    fun clearError() { error = null }

    fun leaveApp() { backgroundAt = android.os.SystemClock.elapsedRealtime() }

    fun returnToApp() {
        if (backgroundAt?.let { android.os.SystemClock.elapsedRealtime() - it >= 180_000 } == true) exitAdmin()
        backgroundAt = null
    }

    fun enterAdmin(secret: String, confirmation: String?, ownerVerified: Boolean) = authenticate(
        "暂时无法验证口令，请重试。",
        { access.enter(secret, confirmation, ownerVerified) },
    ) {
        if (sheet == Sheet.AdminLogin) {
            isAdmin = true
            sheet = null
            tab = Tab.SETTINGS
        }
    }

    fun beginAdminRecovery() {
        if (sheet != Sheet.AdminLogin || !adminConfigured || authenticating) return
        authError = null
        sheet = Sheet.AdminRecovery
    }

    fun resetAdmin(secret: String, confirmation: String, deviceVerified: Boolean,
                   deliberateConfirmation: Boolean, completed: () -> Unit) {
        if (sheet != Sheet.AdminRecovery) return
        val deviceSecure = application.getSystemService(KeyguardManager::class.java).isDeviceSecure
        authenticate("暂时无法重设口令，请重试。", {
            access.reset(secret, confirmation, if (deviceSecure) deviceVerified else deliberateConfirmation)
        }) {
            isAdmin = false
            sheet = null
            tab = Tab.SETTINGS
            completed()
        }
    }

    private fun authenticate(message: String, action: () -> Unit, completed: () -> Unit) {
        if (authenticating) return
        authenticating = true
        authError = null
        viewModelScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { action() }
                completed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                authError = failure.message
            } catch (_: Exception) {
                authError = message
            } finally {
                authenticating = false
            }
        }
    }

    fun exitAdmin() {
        if (!isAdmin) return
        isAdmin = false
        returnToOwnArchive()
    }

    fun returnToOwnArchive() {
        viewedArchive = null
        sheet = null
        tab = Tab.TODAY
    }

    suspend fun switchToArchive(sourceId: String) {
        requireAdminSession()
        val archive = sharedArchives.open(sourceId)
        kotlin.coroutines.coroutineContext.ensureActive()
        requireAdminSession()
        sheet = null
        tab = Tab.TODAY
        viewedArchive = archive
    }

    suspend fun refreshViewedArchive(): ArchiveRefresh {
        requireAdminSession()
        val current = requireNotNull(viewedArchive) { "请先选择要刷新的档案。" }
        val sourceId = current.info.sourceId
        val result = archiveSync.refresh(sourceId)
        if (result != ArchiveRefresh.NO_UPLOAD) {
            val updated = sharedArchives.open(sourceId)
            kotlin.coroutines.coroutineContext.ensureActive()
            if (viewedArchive === current && updated.info.revision > current.info.revision) {
                requireAdminSession()
                viewedArchive = updated
            }
        }
        return result
    }

    private fun requireAdminSession() {
        val expired = backgroundAt?.let { android.os.SystemClock.elapsedRealtime() - it >= 180_000 } == true
        require(isAdmin && !expired) { "请先验证管理员口令。" }
    }

    private fun requireOwnArchive() {
        require(viewedArchive == null) { "当前为只读档案，请先返回我的档案。" }
    }

    private fun requireAdmin() {
        requireOwnArchive()
        requireAdminSession()
    }

    fun update(transform: (CareState) -> CareState) {
        saveAdmin("修改管理设置", transform) {}
    }

    fun saveAdmin(action: String, transform: (CareState) -> CareState, completed: () -> Unit = {}) =
        commit(completed) { before ->
            requireAdmin()
            val after = transform(before)
            if (before == after) before else after.audited(action)
        }

    suspend fun confirmPermanentAction(secret: String, action: suspend (authorize: () -> Unit) -> Unit) {
        requireAdmin()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { access.verify(secret) }
        requireAdmin()
        action(::requireAdmin)
    }

    suspend fun applyPermanentChange(
        authorize: () -> Unit,
        action: String,
        transform: (CareState) -> CareState,
    ) {
        store.update { before ->
            requireOwnArchive()
            authorize()
            val after = transform(before)
            if (before == after) before else after.audited(action)
        }
    }

    fun recordDose(task: DoseTask, amount: java.math.BigDecimal, actual: LocalDateTime, manual: Boolean,
                   edit: Boolean, completed: () -> Unit) {
        val time = LocalDateTime.now()
        val operation: (CareState) -> CareState = { before ->
            if (!edit) {
                require(!before.medicine(task.medicineId).archived) { "此药已归档，请让管理员恢复后再登记。" }
                require(before.doses[task.id]?.status != DoseStatus.SKIPPED) { "已保存的记录需要由管理员更正。" }
            }
            before.take(task, amount, actual, time, edit, manual)
        }
        when {
            edit -> saveAdmin("更正服药记录", operation, completed)
            manual -> saveAdmin("补记服药", operation, completed)
            else -> commit(completed, operation)
        }
    }

    fun respondToDose(task: DoseTask, postpone: Boolean) = commit { before ->
        if (!postpone) requireAdmin()
        if (before.medicines.none { it.id == task.medicineId && !it.archived }) before
        else if (!postpone) before.skip(task) else {
            val current = before.doseTask(task.id) ?: return@commit before
            val due = before.doses[current.id]?.snoozedUntil ?: current.scheduled
            val now = LocalDateTime.now()
            val ringing = MedicationAlarm.active.value?.doses.orEmpty().any { it.id == current.id && it.at == due }
            require(before.medicine(current.medicineId).plan?.paused == false && now >= due &&
                DoseReminderDelivery.wasDelivered(application, current, due) && !ringing) {
                "请等这次服药提醒结束后再延后。"
            }
            before.snooze(current, now)
        }
    }

    fun saveVisit(visit: Visit, eventId: String?, editing: Boolean, done: () -> Unit) {
        if (editing) saveAdmin("更正就诊记录", { it.saveVisit(visit) }, done)
        else commit(done) { before ->
            val saved = if (before.visits.any { it.id == visit.id }) before else before.saveVisit(visit)
            saved.completeEvent(eventId, EventKind.VISIT, visit.id)
        }
    }

    fun savePickup(pickup: Pickup, eventId: String?, editing: Boolean, done: () -> Unit) {
        if (editing) saveAdmin("更正配药记录", { it.correctPickup(pickup, LocalDateTime.now()) }, done)
        else commit(done) { before ->
            require(pickup.lines.all { !before.medicine(it.medicineId).archived }) { "归档药品暂时无法登记入库。" }
            before.receive(pickup, LocalDateTime.now()).completeEvent(eventId, EventKind.PICKUP, pickup.id)
        }
    }

    fun saveSymptom(symptom: Symptom, editing: Boolean, done: () -> Unit) {
        if (editing) saveAdmin("更正病情记录", { it.saveSymptom(symptom) }, done)
        else commit(done) { if (it.symptoms.any { item -> item.id == symptom.id }) it else it.saveSymptom(symptom) }
    }

    fun savePreparation(record: PreparationRecord, editing: Boolean, done: () -> Unit) {
        if (editing) saveAdmin("修改分药记录", { state ->
            require(state.preparations.any { it.id == record.id }) { "这条分药记录已删除。" }
            state.savePreparation(record)
        }, done)
        else commit(done) { state ->
            if (state.preparations.any { it.id == record.id }) state else state.savePreparation(record)
        }
    }

    fun savePreparationPhotos(previousId: String?, photos: List<PreparationPhoto>, done: () -> Unit) =
        saveAdmin(if (previousId == null) "添加分药参考照片" else "编辑分药参考照片", { state ->
            val boxes = state.pillBoxes.mapTo(hashSetOf()) { it.id }
            require(photos.all { it.boxId == null || it.boxId in boxes }) { "关联的药盒已删除，请重新选择。" }
            val existing = state.preparationPhotos
            require(previousId == null || existing.any { it.attachment.id == previousId }) { "参考照片已删除。" }
            val received = photos.associateBy { it.attachment.id }
            val existingIds = existing.mapTo(hashSetOf()) { it.attachment.id }
            state.copy(preparationPhotos = existing.map { received[it.attachment.id] ?: it } +
                photos.filterNot { it.attachment.id in existingIds })
        }, done)

    fun saveCarePlan(event: CareEvent, editing: Boolean, done: () -> Unit) {
        if (editing) {
            val action = if (event.status == EventStatus.CANCELLED) "取消${event.kind.label}计划" else "修改${event.kind.label}计划"
            saveAdmin(action, { before ->
                val current = before.events.firstOrNull { it.id == event.id && it.kind == event.kind }
                if (current == event) before else {
                    require(current != null && !current.finished) { "此计划已结束。" }
                    before.saveEvent(event)
                }
            }, done)
        } else commit(done) { before ->
            require(event.status == EventStatus.PLANNED) { "只能添加待办理的计划。" }
            if (before.events.any { it.id == event.id }) before else before.saveEvent(event)
        }
    }

    private fun CareState.completeEvent(eventId: String?, kind: EventKind, resultId: String): CareState {
        val event = events.firstOrNull { it.id == eventId && it.kind == kind && !it.finished } ?: return this
        return saveEvent(event.copy(status = EventStatus.COMPLETED, resultId = resultId))
    }

    private fun commit(completed: () -> Unit = {}, transform: (CareState) -> CareState) = runOperation {
        store.update { before ->
            requireOwnArchive()
            transform(before)
        }
        completed()
    }

    fun runAdminOperation(task: suspend () -> Unit) = runOperation {
        requireAdmin()
        task()
    }

    suspend fun exportSharedArchive(uri: android.net.Uri, name: String, password: CharArray) {
        requireAdmin()
        sharedArchives.export(uri, name, password, store)
    }

    fun checkArchivePublishingAccess() = requireAdmin()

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

    fun exportBackup(uri: android.net.Uri, completed: () -> Unit) = runAdminOperation {
        store.exportBackup(uri)
        completed()
    }

    suspend fun restoreBackup(uri: android.net.Uri, authorize: () -> Unit) {
        CareBackup.restore(application, uri, store) {
            requireOwnArchive()
            authorize()
        }
        sheet = null
    }

    fun openReminder(intent: Intent) {
        val kind = intent.getStringExtra(ReminderScheduler.EXTRA_KIND) ?: return
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID) ?: return
        pendingReminder = kind to id
    }

    fun routeReminder(state: CareState) {
        val (kind, id) = pendingReminder ?: return
        pendingReminder = null
        if (viewedArchive != null && kind in listOf(ReminderKind.DOSE.name, ReminderKind.EVENT.name, ReminderKind.LOW_STOCK.name)) {
            returnToOwnArchive()
        }
        when (kind) {
            ReminderKind.DOSE.name -> {
                tab = Tab.TODAY
                val task = state.doseTask(id)
                if (task != null && (isAdmin || state.doses[id]?.status !in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED)) &&
                    !state.medicine(task.medicineId).archived) sheet = Sheet.DoseForm(task.medicineId, task)
            }
            ReminderKind.EVENT.name -> {
                tab = Tab.TODAY
                state.events.firstOrNull { it.id == id }?.let { sheet = Sheet.EventForm(it.kind, it) }
            }
            ReminderKind.LOW_STOCK.name -> {
                tab = Tab.TODAY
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
    RECORD("记一笔", Icons.Default.Favorite),
    INVENTORY("库存", Icons.Default.ShoppingCart),
    PREPARATION("分药", Icons.AutoMirrored.Filled.List),
    LOG("日志", Icons.Default.DateRange),
    SETTINGS("设置", Icons.Default.Settings),
}

internal sealed interface Sheet {
    data class MedicineForm(val item: Medicine? = null) : Sheet
    data class MedicineDetail(val id: String, val readOnly: Boolean = false) : Sheet
    data class HomeMedicinePhotos(val id: String) : Sheet
    data class DeleteMedicine(val id: String) : Sheet
    data class PurgeMedicine(val id: String) : Sheet
    data class DoseForm(val medicineId: String, val task: DoseTask? = null) : Sheet
    data class Inventory(val medicineId: String) : Sheet
    data class VisitForm(val item: Visit? = null, val event: CareEvent? = null) : Sheet
    data class VisitDetail(val id: String) : Sheet
    data class PickupForm(val medicineId: String? = null, val event: CareEvent? = null, val item: Pickup? = null) : Sheet
    data class PickupDetail(val id: String) : Sheet
    data class SymptomForm(val item: Symptom? = null) : Sheet
    data class SymptomDetail(val id: String) : Sheet
    data class PreparationForm(val id: String? = null) : Sheet
    data class PreparationDetail(val id: String) : Sheet
    data class PillBoxForm(val id: String? = null, val date: java.time.LocalDate) : Sheet
    data class PreparationPhotoForm(val id: String? = null) : Sheet
    data object ChooseMedicine : Sheet
    data object BrowseMedicines : Sheet
    data object SortMedicines : Sheet
    data object AdminLogin : Sheet
    data object AdminRecovery : Sheet
    data object SharedArchives : Sheet
    data object SwitchArchive : Sheet
    data object LogManagement : Sheet
    data class EventForm(val kind: EventKind, val item: CareEvent? = null, val suggestedTitle: String = "") : Sheet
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
    LaunchedEffect(model.pendingReminder, current) { model.routeReminder(current) }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, maxOf(density.fontScale, current.textSize.scale))) {
        val archive = model.viewedArchive
        if (archive == null) CarePages(model, current, resumeCount)
        else key(archive.info.sourceId) { ArchivePerspective(model, archive) }
    }
}

@Composable
private fun CarePages(model: CareViewModel, state: CareState, resumeCount: Int) {
    val tab = model.tab
    val deliveries by model.deliveredDoseReminders.collectAsStateWithLifecycle(initialValue = emptyMap())
    val ringing by MedicationAlarm.active.collectAsStateWithLifecycle()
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

    LaunchedEffect(model.error, model.sheet != null) {
        val error = model.error ?: return@LaunchedEffect
        if (model.sheet == null) {
            model.clearError()
            notify(error)
        }
    }

    CareTabLayout(tab, select = {
        if (it != model.tab) model.sheet = null
        model.tab = it
    }, snackbar = snackbar) {
        when (tab) {
            Tab.TODAY -> TodayPage(state, now, show, model, deliveries, ringing?.doses.orEmpty())
            Tab.RECORD -> RecordPage(model.isAdmin, show)
            Tab.INVENTORY -> InventoryPage(state, now.toLocalDate(), model.isAdmin, show)
            Tab.PREPARATION -> PreparationPage(state, now.toLocalDate(), show, model)
            Tab.LOG -> CareLogPage(state, model.isAdmin, show)
            Tab.SETTINGS -> AccessPage(state, resumeCount, model, show, notify)
        }
    }

    key(model.sheet) {
        when (val open = model.sheet) {
            null -> Unit
            Sheet.AdminLogin -> AdminLoginDialog(model, close)
            Sheet.AdminRecovery -> AdminRecoveryDialog(model, close) { notify("管理员口令已重设") }
            Sheet.SharedArchives -> SharedArchivesDialog(model, close)
            Sheet.SwitchArchive -> if (model.isAdmin) SwitchArchiveDialog(model, close)
            Sheet.LogManagement -> if (model.isAdmin) LogManagementDialog(state, model, close, show) else Unit
            Sheet.ChooseMedicine, Sheet.BrowseMedicines -> if (open == Sheet.BrowseMedicines || model.isAdmin) CareDialog(
                if (open == Sheet.ChooseMedicine) "选择要补记的药" else "查看药品", close,
            ) {
                val active = state.medicines.filterNot { it.archived }
                if (active.isEmpty()) Body("请联系管理员添加药品。")
                active.forEach { medicine ->
                    OutlinedButton(onClick = {
                        show(if (open == Sheet.ChooseMedicine) Sheet.DoseForm(medicine.id) else Sheet.MedicineDetail(medicine.id))
                    }, modifier = Modifier.fillMaxWidth()) { Text(medicine.name) }
                }
            } else Unit
            is Sheet.MedicineForm -> if (model.isAdmin) MedicineEditor(open.item, close) { medicine, initialStock ->
                model.saveAdmin(if (open.item == null) "添加药品" else "修改药品与用药计划", { previous ->
                    val edited = if (open.item == null) medicine else {
                        val current = previous.medicine(medicine.id)
                        require(current.canUsePackaging(medicine.packaging)) { PACKAGING_CHANGE_REQUIRES_COUNT }
                        medicine.copy(stock = current.stock, sealed = current.sealed, looseEstimated = current.looseEstimated)
                    }
                    val saved = previous.saveMedicine(edited)
                    if (initialStock == null) saved else saved.countStock(medicine.id, initialStock, LocalDateTime.now())
                }) { if (model.sheet == open) show(Sheet.MedicineDetail(medicine.id)) }
            } else Unit
            is Sheet.DeleteMedicine -> if (model.isAdmin) {
                state.medicines.firstOrNull { it.id == open.id && !it.deleted }?.let { medicine ->
                    PermanentChangeDialog(model, "删除药品",
                        "将删除「${medicine.name}」并停用它的提醒。已有服药、配药和库存记录仍可在日志里查看。",
                        close, completed = {
                            if (model.sheet == open) close()
                            notify("已删除${medicine.name}")
                        }) { authorize ->
                        model.applyPermanentChange(authorize, "删除药品 · ${medicine.name}") { it.deleteMedicine(medicine.id) }
                    }
                }
            } else Unit
            is Sheet.PurgeMedicine -> if (model.isAdmin) {
                state.medicines.firstOrNull { it.id == open.id && it.deleted }?.let { medicine ->
                    PermanentChangeDialog(model, "清理药品资料", "将永久删除「${medicine.name}」的剩余资料和附件。",
                        close, completed = {
                            if (model.sheet == open) close()
                            notify("药品资料已清理")
                        }) { authorize ->
                        model.applyPermanentChange(authorize, "清理药品资料 · ${medicine.name}") {
                            it.purgeDeletedMedicine(medicine.id)
                        }
                    }
                }
            } else Unit
            is Sheet.MedicineDetail -> if (state.medicines.any { it.id == open.id }) {
                MedicineDetail(state, open.id, close, show, model, notify, open.readOnly)
            } else Unit
            Sheet.SortMedicines -> if (model.isAdmin) MedicineOrderDialog(state.medicines.filterNot { it.deleted }, close) { order ->
                model.saveAdmin("调整药品顺序", { it.reorderMedicines(order) }) {
                    if (model.sheet == open) close()
                }
            } else Unit
            is Sheet.HomeMedicinePhotos -> if (!state.homePhotoTouchLocked) {
                val photos = state.medicines.firstOrNull { it.id == open.id && !it.deleted }
                    ?.attachments.orEmpty().filter { it.kind == AttachmentKind.PHOTO }
                if (photos.isNotEmpty()) PhotoViewer(photos, startIndex = 0, close = close)
            } else Unit
            is Sheet.Inventory -> if (model.isAdmin) InventoryEditor(state.medicine(open.medicineId), close) { amount ->
                model.saveAdmin("盘点药品", { it.countStock(open.medicineId, amount, LocalDateTime.now()) }) {
                    if (model.sheet == open) show(Sheet.MedicineDetail(open.medicineId))
                }
            } else Unit
            is Sheet.DoseForm -> if (model.isAdmin || (open.task != null &&
                state.doses[open.task.id]?.status !in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED))) {
                DoseEditor(state, open, close) { task, amount, actual, edit ->
                    model.recordDose(task, amount, actual, open.task == null, edit) {
                        if (model.sheet == open) close()
                        notify(if (edit) "已更新服药记录" else "已记录服药")
                    }
                }
            } else Unit
            is Sheet.VisitForm -> if (model.isAdmin || open.item == null) VisitEditor(open.item, open.event, close) { visit ->
                model.saveVisit(visit, open.event?.id, open.item != null) {
                    if (model.sheet == open) show(Sheet.VisitDetail(visit.id))
                }
            } else Unit
            is Sheet.VisitDetail -> state.visits.firstOrNull { it.id == open.id }?.let {
                VisitRecordDetail(it, close, show, model)
            }
            is Sheet.PickupForm -> if (model.isAdmin || open.item == null) PickupEditor(state.medicines, open, close) { pickup ->
                model.savePickup(pickup, open.event?.id, open.item != null) {
                    if (model.sheet == open) show(Sheet.PickupDetail(pickup.id))
                    notify("配药记录已保存，库存已更新")
                }
            } else Unit
            is Sheet.PickupDetail -> state.pickups.firstOrNull { it.id == open.id }?.let {
                PickupRecordDetail(it, state, close, show, model)
            }
            is Sheet.SymptomForm -> if (model.isAdmin || open.item == null) SymptomEditor(open.item, close) { symptom ->
                model.saveSymptom(symptom, open.item != null) {
                    if (model.sheet == open) show(Sheet.SymptomDetail(symptom.id))
                }
            } else Unit
            is Sheet.SymptomDetail -> state.symptoms.firstOrNull { it.id == open.id }?.let {
                SymptomRecordDetail(it, close, show, model)
            }
            is Sheet.PreparationForm -> {
                val previous = state.preparations.firstOrNull { it.id == open.id }
                if (open.id == null || previous != null && model.isAdmin) {
                    PreparationRecordEditor(previous, close) { record ->
                        model.savePreparation(record, editing = previous != null) {
                            if (model.sheet == open) show(Sheet.PreparationDetail(record.id))
                        }
                    }
                }
            }
            is Sheet.PreparationDetail -> state.preparations.firstOrNull { it.id == open.id }?.let {
                PreparationRecordDetail(it, close, show, model)
            }
            is Sheet.PillBoxForm -> if (model.isAdmin) {
                val previous = state.pillBoxes.firstOrNull { it.id == open.id }
                if (open.id == null || previous != null) {
                    val table = remember(state.medicines, state.doses, open.date) { state.preparationTable(open.date) }
                    PillBoxEditor(previous, table, close) { box ->
                        model.saveAdmin("保存药盒 · ${box.name}", { current ->
                            require(previous == null || current.pillBoxes.any { it.id == box.id }) { "此药盒已删除。" }
                            current.savePillBox(box)
                        }) { if (model.sheet == open) close() }
                    }
                }
            } else Unit
            is Sheet.PreparationPhotoForm -> if (model.isAdmin) {
                val previous = state.preparationPhotos.firstOrNull { it.attachment.id == open.id }
                if (open.id == null || previous != null) {
                    PreparationPhotoEditor(previous, state.pillBoxes, close) { photos ->
                        model.savePreparationPhotos(open.id, photos) { if (model.sheet == open) close() }
                    }
                }
            } else Unit
            is Sheet.EventForm -> if (model.isAdmin || open.item == null) {
                EventEditor(open.kind, open.item, open.suggestedTitle, close, show, model) { event ->
                    model.saveCarePlan(event, editing = open.item != null) {
                        if (model.sheet == open) close()
                        if (open.item == null) notify("已添加${event.kind.label}计划")
                    }
                }
            } else EventRecordDetail(open.item, close, show)
        }
    }
    if (model.sheet != null) model.error?.let { message ->
        AlertDialog(onDismissRequest = model::clearError, title = { Text("操作未完成") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = model::clearError) { Text("知道了") } })
    }
}

@Composable
internal fun CareTabLayout(
    tab: Tab,
    select: (Tab) -> Unit,
    snackbar: SnackbarHostState,
    readOnly: Boolean = false,
    header: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(paper).windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    )) {
        header()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(tab) {
                Column(
                    Modifier.fillMaxSize().testTag("page-${tab.name}")
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    content()
                    Spacer(Modifier.height(4.dp))
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        NavigationBar(containerColor = Color.White) {
            Tab.entries.forEach { item ->
                NavigationBarItem(
                    selected = tab == item,
                    onClick = { select(item) },
                    icon = { Icon(item.icon, contentDescription = null) },
                    label = { Text(if (readOnly && item == Tab.RECORD) "就医记录" else item.title) },
                    modifier = Modifier.testTag("tab-${item.name}"),
                )
            }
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
internal fun TodayPage(
    state: CareState,
    now: LocalDateTime,
    show: (Sheet) -> Unit,
    model: CareViewModel? = null,
    deliveries: Map<String, String> = emptyMap(),
    ringing: List<AlarmDose> = emptyList(),
) {
    val weekdays = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
    val date = now.toLocalDate().format(dateLabel)
    val weekday = weekdays[now.dayOfWeek.value - 1]
    if (model == null) PageHeader("${date}的用药情况", "$weekday · 备份当天")
    else PageHeader("今天", "$date · $weekday")
    val dayTasks = state.tasksOn(now.toLocalDate()).filter {
        val record = state.doses[it.id]
        val medicine = state.medicine(it.medicineId)
        !medicine.deleted && record?.manual != true && (!medicine.archived ||
            record?.status in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED))
    }
    val outstanding = state.doses.values.filter {
        it.status == DoseStatus.SNOOZED && it.task.scheduled.toLocalDate() < now.toLocalDate() &&
            !state.medicine(it.task.medicineId).archived
    }.map { it.task }
    val tasks = (outstanding + dayTasks).sortedWith(compareBy<DoseTask> { task ->
        when (state.doses[task.id]?.status) {
            DoseStatus.TAKEN, DoseStatus.SKIPPED -> 2
            else -> if ((state.doses[task.id]?.snoozedUntil ?: task.scheduled) <= now) 0 else 1
        }
    }.thenBy { state.doses[it.id]?.snoozedUntil ?: it.scheduled })
    val done = dayTasks.count { state.doses[it.id]?.status == DoseStatus.TAKEN }
    val due = tasks.firstOrNull {
        state.doses[it.id]?.status !in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED) &&
            (state.doses[it.id]?.snoozedUntil ?: it.scheduled) <= now
    }
    val next = state.nextTask(now)
    val featured = due?.let { it to it.scheduled } ?: next
    val openPhotos: ((String) -> Unit)? = if (state.homePhotoTouchLocked) null else { medicineId ->
        show(Sheet.HomeMedicinePhotos(medicineId))
    }

    Panel(color = forest) {
        val label = when {
            due == null -> "下一次服药"
            model == null -> "备份时待确认"
            else -> "现在该吃药"
        }
        Text(label, color = Color(0xFFBFDED0), style = MaterialTheme.typography.labelLarge)
        if (featured == null) {
            Text("暂无待提醒计划", color = Color.White, style = MaterialTheme.typography.headlineSmall)
        } else {
            val (task, at) = featured
            val medicine = state.medicine(task.medicineId)
            Text(
                if (at.toLocalDate() == now.toLocalDate()) at.toLocalTime().format(hourMinute) else at.readable(),
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                MedicineThumbnail(medicine, onClick = openPhotos?.let { action -> { action(medicine.id) } })
                Text("${medicine.name} · ${task.amount.doseLabel()} ${medicine.unit}", color = Color.White,
                    style = MaterialTheme.typography.titleLarge)
            }
            if (due != null && model != null) Button(
                onClick = { show(Sheet.DoseForm(task.medicineId, task)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = forest),
            ) { Text("已服用") }
        }
        if (dayTasks.isNotEmpty()) {
            LinearProgressIndicator(
                progress = { done.toFloat() / dayTasks.size },
                modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                color = Color(0xFF9BD5BA),
                trackColor = Color(0xFF3D6B5E),
            )
            val progress = if (model == null) "当天已服用" else "今日已服用"
            Text("$progress $done / ${dayTasks.size} 次", color = Color(0xFFBFDED0))
        }
    }

    Section("服药任务")
    if (state.medicines.any { !it.archived }) {
        TextButton(onClick = { show(Sheet.BrowseMedicines) }) { Text("查看药品") }
    }
    if (tasks.isEmpty()) {
        Panel {
            Body(if (model == null) "当天没有安排服药" else "今天没有安排服药")
            if (model != null && state.medicines.isEmpty()) Body("需要添加药品时，请联系管理员。")
        }
    }
    tasks.forEach { task ->
        val record = state.doses[task.id]
        val medicine = state.medicine(task.medicineId)
        val reminderAt = record?.snoozedUntil ?: task.scheduled
        val waiting = reminderAt <= now
        val status = when {
            record?.status == DoseStatus.TAKEN -> "已服用"
            record?.status == DoseStatus.SKIPPED -> "已跳过"
            record?.status == DoseStatus.SNOOZED && !waiting -> "已延后"
            waiting -> "待确认"
            else -> "待服用"
        }
        Panel(Modifier.testTag("dose-task-${task.id}")) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                MedicineThumbnail(medicine, Modifier.padding(end = 8.dp),
                    onClick = openPhotos?.let { action -> { action(medicine.id) } })
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Title(medicine.name)
                    Body("${task.scheduled.toLocalTime().format(hourMinute)} · ${task.amount.doseLabel()} ${medicine.unit}")
                }
                Status(status, if (waiting && record?.status !in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED)) cream
                    else careColors.primaryContainer)
            }
            record?.actual?.let { Body("实际服用 ${it.readable()} · ${record.amount?.doseLabel()} ${medicine.unit}") }
            record?.snoozedUntil?.let { Body("延后至 ${it.readable()}") }
            if (model != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                when (record?.status) {
                    DoseStatus.TAKEN -> if (model.isAdmin) {
                        TextButton(onClick = { show(Sheet.DoseForm(task.medicineId, task)) }) { Text("修改记录") }
                        PermanentRecordButton(model, LogTarget(LogKind.DOSES, task.id), "撤销", "撤销服药记录")
                    }
                    DoseStatus.SKIPPED -> if (model.isAdmin) {
                        TextButton(onClick = { show(Sheet.DoseForm(task.medicineId, task)) }) { Text("补记服药") }
                        PermanentRecordButton(model, LogTarget(LogKind.DOSES, task.id), "撤销跳过", "撤销跳过")
                    }
                    else -> {
                        Button(onClick = { show(Sheet.DoseForm(task.medicineId, task)) }, Modifier.heightIn(min = 52.dp)) { Text("已服用") }
                        if (waiting && medicine.plan?.paused == false && deliveries[task.id] == reminderAt.toString() &&
                            ringing.none { it.id == task.id && it.at == reminderAt }) {
                            TextButton(onClick = { model.respondToDose(task, true) }) { Text("稍后提醒") }
                        }
                        if (model.isAdmin) {
                            TextButton(onClick = { model.respondToDose(task, postpone = false) }) { Text("跳过") }
                        }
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
