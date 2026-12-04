package com.medicinecare.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PhotoViewer(photos: List<Attachment>, startIndex: Int, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        val view = LocalView.current
        DisposableEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            val bars = window?.let { WindowCompat.getInsetsController(it, view) }
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
        }

        val context = LocalContext.current
        val directory = LocalArchiveAttachments.current
        val scope = rememberCoroutineScope()
        val pager = rememberPagerState(initialPage = startIndex) { photos.size }
        var controls by rememberSaveable { mutableStateOf(true) }
        var zoomedPage by remember { mutableIntStateOf(-1) }
        var saving by remember { mutableStateOf(false) }
        var permissionPhoto by rememberSaveable { mutableStateOf<String?>(null) }
        var message by rememberSaveable(pager.currentPage) { mutableStateOf<String?>(null) }
        val photo = photos[pager.currentPage]

        fun save(attachment: Attachment) {
            if (saving) return
            saving = true
            message = null
            scope.launch {
                try {
                    savePhotoToAlbum(context.applicationContext, attachment, directory)
                    message = "已保存到相册"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    message = "照片保存失败，请检查原图和剩余空间后重试。"
                } finally {
                    saving = false
                }
            }
        }

        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val requested = photos.firstOrNull { it.id == permissionPhoto }
            permissionPhoto = null
            if (granted && requested != null) save(requested)
            else if (!granted) message = "允许存储权限后，才能保存到系统相册。"
        }
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("photo-viewer")) {
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().testTag("photo-pager"),
                key = { photos[it].id },
                userScrollEnabled = zoomedPage != pager.currentPage && !saving && permissionPhoto == null,
            ) { index ->
                ZoomablePhoto(photos[index], toggleControls = { controls = !controls }) { zoomed ->
                    if (zoomed) zoomedPage = index else if (zoomedPage == index) zoomedPage = -1
                }
            }
            if (controls) {
                Row(
                    Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.72f))
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回记录", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(photo.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (photos.size > 1) Text("${pager.currentPage + 1} / ${photos.size}",
                            color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        enabled = !saving && permissionPhoto == null && !pager.isScrollInProgress,
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White,
                            disabledContentColor = Color.LightGray),
                        onClick = {
                            if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                ) != PackageManager.PERMISSION_GRANTED) {
                                permissionPhoto = photo.id
                                permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else save(photo)
                        },
                    ) { Text(if (saving) "保存中…" else "保存到相册") }
                }
            }
            message?.let {
                Text(it, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.8f), MaterialTheme.shapes.medium).padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White)
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(attachment: Attachment, toggleControls: () -> Unit, onZoomChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val directory = LocalArchiveAttachments.current
    var loading by remember(attachment) { mutableStateOf(true) }
    val bitmap by produceState<Bitmap?>(null, attachment, directory) {
        value = loadAttachmentBitmap(context, attachment, 3072, directory)
        loading = false
    }
    val image = bitmap
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val toggle by rememberUpdatedState(toggleControls)
    val updateZoom by rememberUpdatedState(onZoomChanged)

    fun changeZoom(newZoom: Float, drag: Offset = Offset.Zero, anchor: Offset = Offset.Zero) {
        if (image == null || viewport == IntSize.Zero) return
        val next = newZoom.coerceIn(1f, 4f)
        val ratio = next / zoom
        val proposed = pan * ratio + anchor * (1f - ratio) + drag
        val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
        val maxX = ((image.width * fit * next - viewport.width) / 2).coerceAtLeast(0f)
        val maxY = ((image.height * fit * next - viewport.height) / 2).coerceAtLeast(0f)
        pan = Offset(proposed.x.coerceIn(-maxX, maxX), proposed.y.coerceIn(-maxY, maxY))
        zoom = next
        updateZoom(zoom > 1f)
    }

    val transform = rememberTransformableState { factor, drag, _ -> changeZoom(zoom * factor, drag) }
    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged {
            viewport = it
            changeZoom(zoom)
        }.transformable(transform, canPan = { zoom > 1f })
            .pointerInput(image) {
                detectTapGestures(onTap = { toggle() }, onDoubleTap = { touch ->
                    val center = Offset(size.width / 2f, size.height / 2f)
                    changeZoom(if (zoom > 1f) 1f else 2.5f, anchor = touch - center)
                })
            }.semantics { onClick(label = "显示或隐藏工具栏") { toggle(); true } },
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image.asImageBitmap(), attachment.name, Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            }, contentScale = ContentScale.Fit)
        } else if (loading) {
            CircularProgressIndicator(color = Color.White)
        } else {
            Text("照片无法打开，文件可能已不可用。", Modifier.padding(20.dp), color = Color.White)
        }
    }
}
