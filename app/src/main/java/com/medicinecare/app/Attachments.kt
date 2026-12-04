@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal class MediaDraft(initial: List<Attachment>) {
    var items by mutableStateOf(initial)
    var importing by mutableStateOf(false)
    var recording by mutableStateOf(false)
    val busy get() = importing || recording
}

private val mediaSaver = Saver<MediaDraft, String>(
    save = { careJson.encodeToString(ListSerializer(Attachment.serializer()), it.items) },
    restore = { MediaDraft(careJson.decodeFromString(ListSerializer(Attachment.serializer()), it)) },
)

@Composable
internal fun rememberMediaDraft(items: List<Attachment> = emptyList()): MediaDraft =
    rememberSaveable(saver = mediaSaver) { MediaDraft(items) }

@Composable
internal fun MediaFields(draft: MediaDraft, audioAllowed: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Attachment?>(null) }
    var renaming by remember { mutableStateOf<Attachment?>(null) }
    val recorder = remember { VisitRecorder(context.applicationContext) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableIntStateOf(0) }

    fun stop() {
        if (!draft.recording) return
        draft.recording = false
        val attachment = recorder.stop()
        if (attachment == null) message = "录音过短或未能保存。"
        else draft.items += attachment
    }

    fun start() {
        try {
            recorder.start(::stop)
            elapsed = 0
            startedAt = SystemClock.elapsedRealtime()
            draft.recording = true
            message = null
        } catch (_: Exception) {
            message = "无法开启录音，请检查麦克风权限和设备状态。"
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) start() else message = "需要麦克风权限才能录制。"
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stopLatest by rememberUpdatedState<() -> Unit> { stop() }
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
    LaunchedEffect(draft.recording) {
        while (draft.recording) {
            elapsed = ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt()
            delay(500)
        }
    }

    fun import(uris: List<Uri>, kind: AttachmentKind) {
        if (uris.isEmpty()) return
        scope.launch {
            draft.importing = true
            message = null
            try {
                val imported = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri -> runCatching { copyAttachment(context, uri, kind) }.getOrNull() }
                }
                draft.items += imported
                if (imported.size != uris.size) message = "部分文件未能导入，请确认文件可读且单个文件不超过 25 MB。"
            } finally {
                draft.importing = false
            }
        }
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        import(it, AttachmentKind.PHOTO)
    }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        import(it, AttachmentKind.AUDIO)
    }
    Title(if (audioAllowed) "图片与录音" else "照片")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(
            onClick = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = !draft.busy,
        ) { Text("添加照片") }
        if (audioAllowed) {
            OutlinedButton(onClick = { audio.launch(arrayOf("audio/*")) }, enabled = !draft.busy) {
                Text("导入录音")
            }
            TextButton(
                onClick = {
                    when {
                        draft.recording -> stop()
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> start()
                        else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                enabled = !draft.importing,
            ) { Text(if (draft.recording) "停止并添加录音" else "开始录音") }
        }
    }
    if (draft.recording) Body("录音中 · ${audioTime(elapsed * 1000)}")
    if (draft.importing) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    draft.items.forEach { attachment ->
        key(attachment.id) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick = { preview = attachment }, enabled = !draft.busy, modifier = Modifier.weight(1f)) {
                    Text(attachment.name)
                }
                TextButton(onClick = { renaming = attachment }, enabled = !draft.busy) { Text("改名") }
                TextButton(onClick = { draft.items = draft.items.filterNot { it.id == attachment.id } }, enabled = !draft.busy) {
                    Text("移除")
                }
            }
        }
    }
    preview?.let { AttachmentDialog(it) { preview = null } }
    renaming?.let { attachment ->
        var name by rememberSaveable(attachment.id) { mutableStateOf(attachment.name) }
        CareDialog("附件改名", { renaming = null }, confirm = {
            draft.items = draft.items.map { if (it.id == attachment.id) it.copy(name = name.trim()) else it }
            renaming = null
        }, confirmEnabled = name.isNotBlank()) { Field("附件名称", name, { name = it }) }
    }
}

@Composable
internal fun AttachmentGallery(items: List<Attachment>) {
    var preview by remember { mutableStateOf<Attachment?>(null) }
    items.forEach { attachment ->
        if (attachment.kind == AttachmentKind.PHOTO) {
            val bitmap = attachmentBitmap(attachment, 800)
            if (bitmap != null) {
                Image(
                    bitmap.asImageBitmap(), attachment.name,
                    Modifier.fillMaxWidth().height(150.dp)
                        .clickable { preview = attachment },
                    contentScale = ContentScale.Fit,
                )
            }
        }
        TextButton(onClick = { preview = attachment }) {
            Text(if (attachment.kind == AttachmentKind.PHOTO) "查看照片 · ${attachment.name}"
                else "播放录音 · ${attachment.name}")
        }
    }
    preview?.let { AttachmentDialog(it) { preview = null } }
}

@Composable
internal fun MedicineThumbnail(medicine: Medicine, modifier: Modifier = Modifier) {
    val photo = medicine.attachments.firstOrNull { it.kind == AttachmentKind.PHOTO } ?: return
    val bitmap = attachmentBitmap(photo, 320) ?: return
    Image(bitmap.asImageBitmap(), "${medicine.name}照片", modifier.size(74.dp), contentScale = ContentScale.Fit)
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
private fun attachmentBitmap(attachment: Attachment, limit: Int): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, attachment, limit) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (attachment.path == null) BitmapFactory.decodeResource(context.resources, R.drawable.example_visit_photo)
                else {
                    val path = attachment.localFile(context)?.absolutePath ?: return@runCatching null
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, bounds)
                    val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                    while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > limit) options.inSampleSize *= 2
                    BitmapFactory.decodeFile(path, options)?.let { orientPhoto(it, path) }
                }
            }.getOrNull()
        }
    }
    return bitmap
}

private fun orientPhoto(bitmap: Bitmap, path: String): Bitmap {
    val orientation = runCatching {
        ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

@Composable
private fun PhotoPreview(attachment: Attachment) {
    val path = attachment.path
    val preview = attachmentBitmap(attachment, 2048)
    if (preview == null) Body("正在读取照片，或文件已不可用。")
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
