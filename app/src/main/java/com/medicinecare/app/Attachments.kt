@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

@Composable
internal fun VisitDetail(
    visit: Visit,
    close: () -> Unit,
    show: (Sheet) -> Unit,
    update: ((CareState) -> CareState) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    val recorder = remember { VisitRecorder(context.applicationContext) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableIntStateOf(0) }
    val recording = startedAt > 0
    var busy by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Attachment?>(null) }
    var removal by remember { mutableStateOf<Attachment?>(null) }

    fun editAttachments(change: (List<Attachment>) -> List<Attachment>) {
        update { state ->
            val current = state.visits.first { it.id == visit.id }
            state.saveVisit(current.copy(attachments = change(current.attachments)))
        }
    }

    fun stopRecording() {
        if (startedAt == 0L) return
        startedAt = 0
        val attachment = recorder.stop()
        if (attachment == null) message = "录音过短或未能保存。"
        else editAttachments { it + attachment }
    }

    fun startRecording() {
        try {
            recorder.start(::stopRecording)
            elapsed = 0
            startedAt = SystemClock.elapsedRealtime()
            message = null
        } catch (_: Exception) {
            message = "无法开启录音，请检查麦克风权限和设备状态。"
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startRecording() else message = "需要麦克风权限才能录制，可在系统应用设置中开启。"
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stopLatest by rememberUpdatedState<() -> Unit> { stopRecording() }
    DisposableEffect(lifecycle, recorder) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopLatest()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stopLatest()
        }
    }
    LaunchedEffect(startedAt) {
        while (startedAt > 0) {
            elapsed = ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt()
            delay(500)
        }
    }

    fun import(uris: List<Uri>, kind: AttachmentKind) {
        if (uris.isEmpty()) return
        scope.launch {
            busy = true
            message = null
            try {
                val results = withContext(Dispatchers.IO) {
                    uris.map { uri -> runCatching { copyAttachment(context, uri, kind) } }
                }
                val imported = results.mapNotNull { it.getOrNull() }
                editAttachments { it + imported }
                if (imported.size != uris.size) message = "有 ${uris.size - imported.size} 项未能导入，请确认文件可读且未超过 25 MB。"
            } finally {
                busy = false
            }
        }
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        import(it, AttachmentKind.PHOTO)
    }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        import(it, AttachmentKind.AUDIO)
    }
    CareDialog("就诊详情", close) {
        Title(visit.hospital)
        Body(listOf(visit.date.toString(), visit.department).filter { it.isNotBlank() }.joinToString(" · "))
        if (visit.notes.isNotBlank()) Panel { Title("就诊要点"); Body(visit.notes) }
        if (visit.advice.isNotBlank()) Panel { Title("医嘱"); Body(visit.advice) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { show(Sheet.VisitForm(visit)) }, enabled = !busy && !recording) { Text("编辑就诊") }
            TextButton(onClick = {
                show(Sheet.EventForm(EventKind.VISIT, suggestedTitle = "${visit.hospital}复诊"))
            }, enabled = !busy && !recording) { Text("安排复诊") }
        }

        Section("图片与录音")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                enabled = !busy && !recording) { Text("添加图片") }
            OutlinedButton(onClick = { audio.launch(arrayOf("audio/*")) }, enabled = !busy && !recording) { Text("导入录音") }
            TextButton(onClick = {
                when {
                    recording -> stopRecording()
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                        startRecording()
                    else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }, enabled = !busy) { Text(if (recording) "停止并保存录音" else "开始录音") }
        }
        if (recording) Body("录音中 · ${audioTime(elapsed * 1000)}")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (visit.attachments.isEmpty()) Body("暂无附件")
        visit.attachments.forEach { attachment ->
            Panel {
                Title(attachment.name)
                Body(if (attachment.path == null) "示例${attachment.kind.label}" else attachment.kind.label)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    TextButton(onClick = { show(Sheet.AttachmentPreview(attachment, visit.id)) }, enabled = !busy && !recording) {
                        Text(if (attachment.kind == AttachmentKind.PHOTO) "预览图片" else "播放录音")
                    }
                    TextButton(onClick = { rename = attachment }) { Text("重命名") }
                    TextButton(onClick = { removal = attachment }) { Text("移除") }
                }
            }
        }
    }

    rename?.let { attachment ->
        var name by rememberSaveable(attachment.id) { mutableStateOf(attachment.name) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("重命名附件") }, text = {
            Field("附件名称", name, { name = it })
        }, confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                editAttachments { list -> list.map { if (it.id == attachment.id) it.copy(name = name.trim()) else it } }
                rename = null
            }) { Text("保存") }
        }, dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } })
    }

    removal?.let { attachment ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text("移除附件？") },
            text = { Text(attachment.name) },
            confirmButton = {
                TextButton(onClick = {
                    editAttachments { list -> list.filterNot { it.id == attachment.id } }
                    removal = null
                }) { Text("移除") }
            }, dismissButton = { TextButton(onClick = { removal = null }) { Text("取消") } })
    }
}

private fun copyAttachment(context: Context, uri: Uri, kind: AttachmentKind): Attachment {
    val resolver = context.contentResolver
    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    val temporary = File.createTempFile("attachment-", ".media", attachmentDirectory(context))
    try {
        resolver.openInputStream(uri)?.use { input ->
            temporary.outputStream().use { output ->
                if (input.copyLimited(output, MAX_ATTACHMENT_BYTES) == 0L) throw IOException("Attachment is empty")
            }
        } ?: throw IOException("Attachment unavailable")
        return Attachment(name = displayName ?: kind.label, kind = kind, path = temporary.name)
    } catch (error: Exception) {
        temporary.delete()
        throw error
    }
}

@Composable
internal fun AttachmentDialog(attachment: Attachment, close: () -> Unit) {
    CareDialog(attachment.name, close) {
        when (attachment.kind) {
            AttachmentKind.PHOTO -> PhotoPreview(attachment)
            AttachmentKind.AUDIO -> AudioPreview(attachment)
        }
    }
}

@Composable
private fun PhotoPreview(attachment: Attachment) {
    val context = LocalContext.current
    val path = attachment.localFile(context)?.absolutePath
    var loading by remember(attachment.id) { mutableStateOf(true) }
    val bitmap by produceState<Bitmap?>(null, attachment.id) {
        value = withContext(Dispatchers.IO) {
            if (attachment.path == null) BitmapFactory.decodeResource(context.resources, R.drawable.example_visit_photo)
            else if (path == null) null
            else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2
                BitmapFactory.decodeFile(path, options)
            }
        }
        loading = false
    }
    val preview = bitmap
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (preview == null) Body("无法打开此图片")
    else {
        var zoom by remember(path) { mutableFloatStateOf(1f) }
        var pan by remember(path) { mutableStateOf(Offset.Zero) }
        Body("双指缩放图片")
        Box(Modifier.fillMaxWidth().height(320.dp).clipToBounds().pointerInput(path) {
            detectTransformGestures { _, movement, scale, _ ->
                zoom = (zoom * scale).coerceIn(1f, 4f)
                val maxX = size.width * (zoom - 1) / 2
                val maxY = size.height * (zoom - 1) / 2
                pan = Offset((pan.x + movement.x).coerceIn(-maxX, maxX), (pan.y + movement.y).coerceIn(-maxY, maxY))
            }
        }) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = attachment.name,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = pan.x
                    translationY = pan.y
                },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

@Composable
private fun AudioPreview(attachment: Attachment) {
    val context = LocalContext.current
    var player by remember(attachment.id) { mutableStateOf<MediaPlayer?>(null) }
    var error by remember(attachment.id) { mutableStateOf(false) }
    var playing by remember(attachment.id) { mutableStateOf(false) }
    var position by remember(attachment.id) { mutableIntStateOf(0) }
    var duration by remember(attachment.id) { mutableIntStateOf(0) }
    DisposableEffect(attachment.id) {
        val media = MediaPlayer()
        try {
            if (attachment.path == null) {
                requireNotNull(context.resources.openRawResourceFd(R.raw.example_visit)).use {
                    media.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }
            } else media.setDataSource(requireNotNull(attachment.localFile(context)).absolutePath)
            media.setOnPreparedListener {
                duration = it.duration.coerceAtLeast(0)
                player = it
            }
            media.setOnCompletionListener { playing = false; position = duration }
            media.setOnErrorListener { _, _, _ -> error = true; playing = false; true }
            media.prepareAsync()
        } catch (_: Exception) {
            error = true
        }
        onDispose { media.release() }
    }
    LaunchedEffect(playing, player) {
        while (playing) {
            position = player?.currentPosition ?: 0
            delay(150)
        }
    }
    if (error) {
        Body("无法播放此录音")
    } else {
        Slider(
            value = position.coerceIn(0, duration).toFloat(),
            onValueChange = { value ->
                position = value.toInt()
                player?.seekTo(position)
            },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = duration > 0,
        )
        Body("${audioTime(position)} / ${audioTime(duration)}")
        Button(enabled = player != null, onClick = {
            player?.let {
                if (playing) it.pause() else {
                    if (position >= duration) { it.seekTo(0); position = 0 }
                    it.start()
                }
                playing = !playing
            }
        }) { Text(if (playing) "暂停" else "播放") }
    }
}

private fun audioTime(millis: Int): String {
    val seconds = millis / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
