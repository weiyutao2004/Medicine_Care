package com.medicinecare.app

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.resume

internal const val PHOTO_ALBUM = "用药管家"

internal suspend fun savePhotoToAlbum(context: Context, attachment: Attachment, directory: File? = null): Uri = withContext(Dispatchers.IO) {
    require(attachment.kind == AttachmentKind.PHOTO)
    val file = attachment.localFile(context, directory)
    val source: () -> InputStream = if (attachment.path == null) {
        { context.resources.openRawResource(R.raw.example_visit_photo) }
    } else {
        if (file?.isFile != true) throw IOException("Original photo is missing")
        ({ file.inputStream() })
    }
    // Imported and restored files may have a .media suffix or a user-edited name.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    source().use { BitmapFactory.decodeStream(it, null, bounds) }
    val mime = bounds.outMimeType?.takeIf { it.startsWith("image/") } ?: throw IOException("Unknown photo format")
    val extension = if (mime == "image/jpeg") "jpg" else MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        ?: throw IOException("Unsupported album format")
    val name = attachment.name.substringBeforeLast('.', attachment.name).map { character ->
        if (character.isISOControl() || character in "/\\:*?\"<>|") '_' else character
    }.joinToString("").trim { it.isWhitespace() || it == '.' }.take(60).ifBlank { "照片" }
    if (Build.VERSION.SDK_INT >= 29) saveMediaStorePhoto(context, "$name.$extension", mime, source)
    else saveLegacyPhoto(context, name, extension, mime, source)
}

@RequiresApi(29)
private suspend fun saveMediaStorePhoto(context: Context, name: String, mime: String, source: () -> InputStream): Uri {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$PHOTO_ALBUM")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: throw IOException("Could not create album image")
    var complete = false
    try {
        val output = resolver.openOutputStream(uri) ?: throw IOException("Could not open album image")
        output.use { destination -> source().use { it.copyTo(destination) } }
        currentCoroutineContext().ensureActive()
        val published = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        if (resolver.update(uri, published, null, null) != 1) throw IOException("Could not publish album image")
        complete = true
        return uri
    } finally {
        if (!complete) runCatching { resolver.delete(uri, null, null) }
    }
}

@Suppress("DEPRECATION")
private suspend fun saveLegacyPhoto(context: Context, name: String, extension: String, mime: String,
                                    source: () -> InputStream): Uri {
    val album = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), PHOTO_ALBUM)
    if (!album.isDirectory && !album.mkdirs() && !album.isDirectory) throw IOException("Could not create album")
    val file = generateSequence(0) { it + 1 }.map { index ->
        val stem = if (index == 0) name else "$name ($index)"
        File(album, "$stem.$extension")
    }.first { it.createNewFile() }
    var complete = false
    try {
        file.outputStream().use { destination -> source().use { it.copyTo(destination) } }
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val result = withTimeoutOrNull(15_000) {
                suspendCancellableCoroutine<Uri?> { continuation ->
                    MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf(mime)) { _, uri ->
                        continuation.resume(uri)
                    }
                }
            } ?: throw IOException("Could not scan album image")
            complete = true
            result
        }
    } finally {
        if (!complete) file.delete()
    }
}
