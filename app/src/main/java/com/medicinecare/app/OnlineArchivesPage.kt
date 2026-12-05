@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.graphics.Bitmap
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun OnlineArchivesDialog(
    model: CareViewModel,
    close: () -> Unit,
    openArchive: (OpenSharedArchive) -> Unit,
) {
    val service = model.archiveSync
    val scope = rememberCoroutineScope()
    var publishing by rememberSaveable { mutableStateOf(model.isAdmin) }
    var address by rememberSaveable { mutableStateOf("") }
    var displayName by rememberSaveable { mutableStateOf("") }
    var publishCode by remember { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    var disconnecting by remember { mutableStateOf(false) }
    var ending by remember { mutableStateOf<SharedPublisherView?>(null) }
    var deviceName by rememberSaveable {
        mutableStateOf(Build.MODEL.orEmpty().filterNot(Char::isISOControl).take(40).ifBlank { "我的手机" })
    }
    var state by remember { mutableStateOf<ArchiveSyncOverview?>(null) }
    var cached by remember { mutableStateOf<Map<String, SharedArchiveInfo>>(emptyMap()) }
    var devices by remember { mutableStateOf<List<RelayDevice>?>(null) }
    var pairing by remember { mutableStateOf<ArchivePairing?>(null) }
    var invite by remember { mutableStateOf<SharedInviteView?>(null) }
    var revoking by remember { mutableStateOf<RelayDevice?>(null) }
    var forgetting by remember { mutableStateOf<SharedReaderView?>(null) }
    var rotating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        state = service.overview()
        cached = model.sharedArchives.list().associateBy { it.sourceId }
    }

    LaunchedEffect(service) {
        try {
            reload()
            if (displayName.isBlank()) displayName = model.sharedArchives.senderName()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "暂时无法读取联网共享设置。"
        }
    }

    fun operate(fallback: String, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        error = null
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

    fun publishAction(fallback: String, task: suspend () -> Unit) = operate(fallback) {
        model.checkArchivePublishingAccess()
        task()
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val qr = result.contents ?: return@rememberLauncherForActivityResult
        message = null
        try {
            pairing = ArchivePairing.parseQr(qr)
            error = null
        } catch (invalid: IllegalArgumentException) {
            error = invalid.message
        }
    }

    CareDialog("联网共享", { if (!busy) close() }) {
        if (model.isAdmin) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !publishing, onClick = { publishing = false }, enabled = !busy, label = { Text("接收档案") })
                FilterChip(selected = publishing, onClick = { publishing = true }, enabled = !busy, label = { Text("发布我的档案") })
            }
        }
        if (publishing && model.isAdmin) {
            val publisher = state?.publisher
            when {
                state == null -> if (error == null) Body("正在读取发布设置。")
                publisher == null || editing -> {
                    val newConnection = publisher == null || publisher.address != address.trim().trimEnd('/')
                    if (publisher == null) Body("启用共享后，获授权的家人可查看完整记录和附件。")
                    else if (newConnection) Body("更换服务器会建立新的共享，家人需要重新扫码。旧发布会保存在下方，可稍后结束。")
                    else Body("修改档案名称后，接收手机会在下次刷新新版备份时看到新名称。")
                    Field("服务器地址", address, { if (it.length <= 256) address = it }, supporting = "例如 https://care.example.com")
                    Field("档案名称", displayName, { if (it.length <= 60) displayName = it })
                    if (newConnection) OutlinedTextField(
                        value = publishCode,
                        onValueChange = { if (it.length <= 64) publishCode = it },
                        label = { Text("发布授权码") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val target = address
                            publishAction("无法连接服务器，请核对 HTTPS 地址和证书。") {
                                service.test(target)
                                message = "服务器连接成功。"
                            }
                        }, enabled = !busy && address.isNotBlank()) { Text("测试连接") }
                        Button(onClick = {
                            val target = address
                            val name = displayName
                            val code = publishCode
                            publishCode = ""
                            publishAction("配置失败，请检查服务器和发布授权码。") {
                                service.configure(target, code, name, edit = publisher != null)
                                editing = false
                                devices = null
                                reload()
                                message = if (newConnection) "发布已配置。可以先上传一份备份，再邀请家人。" else "档案名称已保存。"
                            }
                        }, enabled = !busy && address.isNotBlank() && displayName.isNotBlank() &&
                            (!newConnection || publishCode.isNotBlank())) {
                            Text("保存发布设置")
                        }
                        if (publisher != null) TextButton(onClick = {
                            publishCode = ""; editing = false
                        }, enabled = !busy) { Text("取消修改") }
                    }
                }
                else -> {
                    Title(publisher.displayName)
                    Body(publisher.address)
                    val uploaded = publisher.lastUploadAt
                    Body(if (uploaded == null) "尚未上传备份" else "上次上传 ${displaySyncTime(uploaded)}")
                    publisher.lastIssue?.let { Body(it) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            address = publisher.address
                            displayName = publisher.displayName
                            publishCode = ""
                            editing = true
                        }, enabled = !busy) { Text("修改发布设置") }
                        TextButton(onClick = { disconnecting = true }, enabled = !busy) { Text("断开本机") }
                        TextButton(onClick = { ending = publisher }, enabled = !busy) { Text("结束发布") }
                    }
                    if (publisher.rotationPending) {
                        Body("密钥更换等待完成，请重试。")
                        Button(onClick = { rotating = true }, enabled = !busy) { Text("继续更换密钥") }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                publishAction("无法完成上传，请检查网络和服务器。") {
                                    try {
                                        service.upload()
                                        message = "加密备份已上传。"
                                    } finally {
                                        reload()
                                    }
                                }
                            }, enabled = !busy) { Text("立即上传") }
                            OutlinedButton(onClick = {
                                publishAction("无法生成邀请，请检查服务器连接。") { invite = service.issueInvite() }
                            }, enabled = !busy) { Text("生成邀请二维码") }
                        }
                        val localBackup = state?.localAutoBackupEnabled == true
                        FilterChip(
                            selected = publisher.automatic,
                            onClick = {
                                publishAction("无法保存自动上传设置。") {
                                    service.automatic(!publisher.automatic)
                                    reload()
                                }
                            },
                            enabled = !busy && (localBackup || publisher.automatic),
                            label = { Text("自动备份后上传") },
                        )
                        if (!localBackup) Body("开启本机自动备份后，即可按相同频率自动上传。")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                publishAction("无法读取授权设备。") { devices = service.devices() }
                            }, enabled = !busy) { Text("已授权设备") }
                            TextButton(onClick = { rotating = true }, enabled = !busy) { Text("更换共享密钥") }
                        }
                        devices?.let { rows ->
                            if (rows.isEmpty()) Body("暂无已授权设备")
                            rows.forEach { device ->
                                key(device.id) {
                                    Panel {
                                        Title(device.label)
                                        Body("配对于 ${displaySyncTime(device.pairedAt * 1000)}")
                                        TextButton(onClick = { revoking = device }, enabled = !busy) { Text("撤销访问") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val disconnected = state?.disconnected.orEmpty()
            if (disconnected.isNotEmpty()) Section("已断开的发布")
            disconnected.forEach { entry ->
                key(entry.address, entry.shareId) {
                    Panel {
                        Title(entry.displayName)
                        Body(entry.address)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (publisher == null) TextButton(onClick = {
                                publishAction("暂时无法重新连接此发布。") {
                                    service.reconnect(entry.address, entry.shareId)
                                    reload()
                                    message = "已重新连接。"
                                }
                            }, enabled = !busy) { Text("重新连接") }
                            TextButton(onClick = { ending = entry }, enabled = !busy) { Text("结束旧发布") }
                        }
                    }
                }
            }
        } else {
            Body("扫一次分享人生成的邀请二维码，之后可以在这里刷新对方的只读档案。")
            Button(onClick = {
                scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("请扫描用药管家邀请二维码").setBeepEnabled(false).setOrientationLocked(false))
            }, enabled = !busy) { Text("扫码添加档案") }
            if (state?.readers?.isEmpty() == true) Body("暂无联网档案")
            state?.readers.orEmpty().forEach { reader ->
                key(reader.sourceId) {
                    val copy = cached[reader.sourceId]
                    Panel {
                        Title(copy?.displayName ?: reader.displayName)
                        Body(if (copy == null) "尚未下载备份" else "数据截至 ${copy.timeLabel()}（备份时区）")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                operate("刷新未完成，请检查网络或查看已有副本。") {
                                    val result = service.refresh(reader.sourceId)
                                    reload()
                                    if (result == ArchiveRefresh.NO_UPLOAD && cached[reader.sourceId] == null) {
                                        message = "分享人尚未上传备份。"
                                    } else {
                                        openArchive(model.sharedArchives.open(reader.sourceId))
                                    }
                                }
                            }, enabled = !busy) { Text("刷新并打开") }
                            if (copy != null) {
                                TextButton(onClick = {
                                    operate("暂时无法打开本机副本。") { openArchive(model.sharedArchives.open(reader.sourceId)) }
                                }, enabled = !busy) { Text("查看本机副本") }
                            }
                            TextButton(onClick = { forgetting = reader }, enabled = !busy) { Text("移除连接") }
                        }
                    }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Body(it) }
        Failure(error)
    }

    pairing?.let { scanned ->
        CareDialog("确认添加档案", { if (!busy) pairing = null }, confirmLabel = "添加",
            confirmEnabled = !busy && deviceName.isNotBlank(), confirm = {
                val name = deviceName
                pairing = null
                operate("配对未完成，请检查网络或向分享人索取新码。") {
                    val id = service.join(scanned, name)
                    reload()
                    val refreshed = try {
                        service.refresh(id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message = "已配对，暂未下载备份，可在档案列表中刷新。"
                        return@operate
                    }
                    reload()
                    message = if (refreshed == ArchiveRefresh.NO_UPLOAD) "已配对，等待分享人上传备份。" else "已添加档案。"
                }
            }) {
            Title(scanned.displayName)
            Body(scanned.address)
            Field("这台手机的名称", deviceName, { if (it.length <= 40) deviceName = it }, supporting = "分享人可用这个名称辨认设备。")
        }
    }

    invite?.let { item ->
        if (model.isAdmin) {
            InviteCodeDialog(item) { invite = null }
        } else {
            LaunchedEffect(item) { invite = null }
        }
    }
    revoking?.let { target ->
        CareDialog("撤销设备访问", { revoking = null }, confirmLabel = "确认撤销", confirm = {
            revoking = null
            publishAction("暂时无法撤销设备。") {
                service.revoke(target.id)
                devices = service.devices()
                message = "已撤销 ${target.label} 下载后续备份的权限。"
            }
        }) { Body("撤销「${target.label}」的服务器下载权限。对方已经下载的副本仍可在本机打开。") }
    }
    forgetting?.let { target ->
        var removeCopy by remember(target.sourceId) { mutableStateOf(false) }
        CareDialog("移除共享连接", { forgetting = null }, confirmLabel = "确认移除", confirm = {
            forgetting = null
            operate("暂时无法移除连接。") {
                service.forget(target.sourceId, removeLocalCopy = removeCopy)
                reload()
            }
        }) {
            Body("移除「${target.displayName}」在这台手机上的联网连接。")
            if (cached[target.sourceId] != null) FilterChip(selected = removeCopy, onClick = { removeCopy = !removeCopy },
                label = { Text("同时移除本机副本") })
        }
    }
    if (disconnecting) {
        CareDialog("断开本机发布", { disconnecting = false }, confirmLabel = "确认断开", confirm = {
            disconnecting = false
            publishAction("暂时无法断开发布。") {
                service.disconnect()
                devices = null
                reload()
                message = "本机已停止发布。可在已断开的发布中重新连接或结束发布。"
            }
        }) { Body("此手机会停止上传。服务器上的备份和已授权的接收设备仍可继续使用。") }
    }
    ending?.let { target ->
        PermanentChangeDialog(model, "结束发布",
            "将删除「${target.displayName}」在服务器上的备份，撤销所有接收设备和未使用的邀请。对方已下载的本机副本仍可查看。",
            close = { ending = null }, confirmLabel = "确认结束发布", completed = {
                ending = null
                devices = null
                message = "已结束发布并删除服务器备份。"
            }) { authorize ->
            service.endPublishing(target.address, target.shareId, authorize)
            reload()
        }
    }
    if (rotating) {
        PermanentChangeDialog(model, "更换共享密钥",
            "更换会删除服务器上的旧备份。请重新上传，并让仍获授权的接收手机重新扫码。",
            close = { rotating = false }, confirmLabel = "更换密钥", completed = {
                rotating = false
                devices = null
                message = "共享密钥已更换，可重新上传和邀请家人。"
            }) { authorize ->
            try {
                service.rotate(authorize)
            } finally {
                reload()
            }
        }
    }
}

@Composable
private fun InviteCodeDialog(invite: SharedInviteView, close: () -> Unit) {
    CareDialog("让家人扫描", close) {
        val view = LocalView.current
        DisposableEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        val bitmap = remember(invite.qr) {
            val side = 484
            val matrix = archiveQr(invite.qr, side)
            val pixels = IntArray(side * side) { index ->
                if (matrix[index % side, index / side]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
            Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        Body("请让家人打开「联网共享 → 扫码添加档案」，扫描一次。这个二维码包含共享密钥，请当面出示。")
        Body("邀请码可使用一次，${displaySyncTime(invite.expiresAt * 1000)} 到期。")
        Image(bitmap, contentDescription = "一次性共享邀请二维码", modifier = Modifier.size(228.dp))
    }
}

private fun displaySyncTime(timestamp: Long): String =
    Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
