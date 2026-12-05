@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SwitchArchiveDialog(model: CareViewModel, close: () -> Unit) {
    var archives by remember { mutableStateOf<List<SharedArchiveInfo>?>(null) }
    var opening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val currentSource = model.viewedArchive?.info?.sourceId

    LaunchedEffect(model.sharedArchives) {
        try {
            archives = model.sharedArchives.list()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "暂时无法读取已接收的档案。"
        }
    }

    CareDialog("切换用户", close, error = error) {
        OutlinedButton(onClick = model::returnToOwnArchive, enabled = currentSource != null && !opening) {
            Text(if (currentSource == null) "我的档案 · 当前" else "我的档案")
        }
        if ((archives == null && error == null) || opening) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (archives?.isEmpty() == true) Body("先在「异地档案」接收或导入备份，即可切换查看。")
        archives.orEmpty().forEach { info ->
            key(info.sourceId) {
                Panel {
                    val selected = info.sourceId == currentSource
                    OutlinedButton(onClick = {
                        opening = true
                        error = null
                        scope.launch {
                            try {
                                model.switchToArchive(info.sourceId)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: IllegalArgumentException) {
                                error = failure.message ?: "暂时无法打开档案。"
                            } catch (_: Exception) {
                                error = "暂时无法打开档案，请前往「异地档案」检查本机副本。"
                            } finally {
                                opening = false
                            }
                        }
                    }, enabled = !selected && !opening) {
                        Text(if (selected) "${info.displayName} · 当前" else info.displayName)
                    }
                    Body("数据截至 ${info.timeLabel()}（备份时区）")
                }
            }
        }
    }
}

@Composable
internal fun ArchivePerspective(model: CareViewModel, archive: OpenSharedArchive) {
    val tab = model.tab
    val state = archive.state
    val info = archive.info
    val asOf = info.backupTime().toLocalDateTime()
    var detail by remember(tab, info.revision) { mutableStateOf<Sheet?>(null) }
    var switching by rememberSaveable { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val canRefresh by produceState(false, info.sourceId) {
        try {
            value = model.archiveSync.overview().readers.any { it.sourceId == info.sourceId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The cached archive is still available when the connection settings cannot be read.
        }
    }
    val show: (Sheet) -> Unit = { detail = it }

    fun refresh() {
        if (refreshing) return
        refreshing = true
        snackbar.currentSnackbarData?.dismiss()
        scope.launch {
            val message = try {
                when (model.refreshViewedArchive()) {
                    ArchiveRefresh.NO_UPLOAD -> "分享人尚未上传可用的备份。"
                    ArchiveRefresh.CURRENT -> "档案已是最新备份。"
                    ArchiveRefresh.UPDATED -> "档案已更新。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                failure.message ?: "刷新未完成，仍在查看本机副本。"
            } catch (_: Exception) {
                "刷新未完成，仍在查看本机副本。"
            } finally {
                refreshing = false
            }
            snackbar.showSnackbar(message)
        }
    }

    BackHandler(enabled = detail == null && !switching, onBack = model::returnToOwnArchive)
    CompositionLocalProvider(LocalArchiveAttachments provides archive.attachments) {
        CareTabLayout(tab, select = { model.tab = it }, snackbar = snackbar, readOnly = true, header = {
            Column(Modifier.fillMaxWidth().background(careColors.primaryContainer).padding(horizontal = 20.dp, vertical = 6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(info.displayName, Modifier.weight(1f).testTag("archive-perspective-title"),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Status("只读档案")
                }
                Body("数据截至 ${info.timeLabel()}（备份时区）")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = model::returnToOwnArchive) { Text("返回我的档案") }
                    if (canRefresh) TextButton(onClick = ::refresh, enabled = !refreshing) {
                        Text(if (refreshing) "正在刷新" else "刷新档案")
                    }
                }
                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }) {
            when (tab) {
                Tab.TODAY -> TodayPage(state, asOf, show)
                Tab.RECORD -> ArchiveCareRecords(state, show)
                Tab.INVENTORY -> InventoryPage(state, asOf.toLocalDate(), isAdmin = false, show = show)
                Tab.PREPARATION -> PreparationPage(state, asOf.toLocalDate(), show)
                Tab.LOG -> CareLogPage(state, isAdmin = false, show = show)
                Tab.SETTINGS -> {
                    PageHeader("设置")
                    Panel {
                        Title(info.displayName)
                        Body("备份时区 · ${info.timeZone}")
                    }
                    OutlinedButton(onClick = { switching = true }, enabled = !refreshing) { Text("切换用户") }
                    OutlinedButton(onClick = model::exitAdmin) { Text("退出管理") }
                }
            }
        }
        ArchiveDetail(state, detail, { detail = null }, show)
        if (switching) SwitchArchiveDialog(model) { switching = false }
    }
}

@Composable
private fun ArchiveCareRecords(state: CareState, show: (Sheet) -> Unit) {
    var kind by rememberSaveable { mutableStateOf<LogKind?>(null) }
    PageHeader("就医记录")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("安排") })
        listOf(LogKind.VISITS, LogKind.PICKUPS, LogKind.SYMPTOMS).forEach { item ->
            FilterChip(selected = kind == item, onClick = { kind = item }, label = { Text(item.title) })
        }
    }
    val selected = kind
    if (selected == null) {
        if (state.events.isEmpty()) Panel { Body("暂无就医安排") }
        state.events.sortedByDescending { it.at }.forEach { EventCard(it, show) }
    } else {
        val entries = remember(state, selected) { state.logItems().filter { it.kind == selected } }
        LogEntries(entries, isAdmin = false, show = show)
    }
}

@Composable
internal fun ArchiveDetail(state: CareState, detail: Sheet?, close: () -> Unit, show: (Sheet) -> Unit) {
    key(detail) {
        when (detail) {
            Sheet.BrowseMedicines -> CareDialog("查看药品", close) {
                state.medicines.filterNot { it.archived }.forEach { medicine ->
                    OutlinedButton(onClick = { show(Sheet.MedicineDetail(medicine.id, readOnly = true)) },
                        modifier = Modifier.fillMaxWidth()) { Text(medicine.name) }
                }
            }
            is Sheet.MedicineDetail -> if (state.medicines.any { it.id == detail.id }) {
                MedicineDetail(state, detail.id, close, show, readOnly = true)
            }
            is Sheet.HomeMedicinePhotos -> if (!state.homePhotoTouchLocked) {
                val photos = state.medicines.firstOrNull { it.id == detail.id && !it.deleted }
                    ?.attachments.orEmpty().filter { it.kind == AttachmentKind.PHOTO }
                if (photos.isNotEmpty()) PhotoViewer(photos, startIndex = 0, close = close)
            }
            is Sheet.VisitDetail -> state.visits.firstOrNull { it.id == detail.id }?.let {
                VisitRecordDetail(it, close, show)
            }
            is Sheet.PickupDetail -> state.pickups.firstOrNull { it.id == detail.id }?.let {
                PickupRecordDetail(it, state, close, show)
            }
            is Sheet.SymptomDetail -> state.symptoms.firstOrNull { it.id == detail.id }?.let {
                SymptomRecordDetail(it, close, show)
            }
            is Sheet.PreparationDetail -> state.preparations.firstOrNull { it.id == detail.id }?.let {
                PreparationRecordDetail(it, close, show)
            }
            is Sheet.EventForm -> detail.item?.let { EventRecordDetail(it, close) }
            else -> Unit
        }
    }
}
