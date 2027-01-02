package org.droidmatrix.droidgallery

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size

/** A document provider may not generate video thumbnails for files it can open. */
internal fun videoThumbnail(context: Context, uri: Uri, size: Size): Bitmap? {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 29) {
        val indexed = if (uri.authority == MediaStore.AUTHORITY) uri else
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
        if (indexed != null) {
            runCatching { resolver.loadThumbnail(indexed, size, null) }.getOrNull()?.let { return it }
        }
    }
    return runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(descriptor.fileDescriptor)
                if (Build.VERSION.SDK_INT >= 27) {
                    retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size.width, size.height)
                } else {
                    retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                        val scale = minOf(size.width.toFloat() / frame.width, size.height.toFloat() / frame.height, 1f)
                        val scaled = Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1),
                            (frame.height * scale).toInt().coerceAtLeast(1), true)
                        if (scaled !== frame) frame.recycle()
                        scaled
                    }
                }
            } finally {
                retriever.release()
            }
        }
    }.getOrNull()
}
