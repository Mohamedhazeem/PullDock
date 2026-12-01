package com.pulldock.data.download

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream

/**
 * Generates a thumbnail for a completed library file on demand.
 *
 * This is intentionally NOT called during download or completion (that blocked the
 * completion path and froze the UI on large files). Instead the Library triggers it
 * lazily, off the main thread, only for items that are already shown and still lack a
 * thumbnail. The result is cached under `cacheDir/thumbnails/<id>.jpg` and persisted on
 * the library row, so it is generated at most once per item.
 */
object LazyThumbnailGenerator {

    /** Generate (or return an existing) thumbnail file URI for [path]; null if unsupported. */
    fun generate(context: Context, path: String, id: String): String? {
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return null
        val directory = File(context.cacheDir, "thumbnails").apply { mkdirs() }
        val output = File(directory, "$id.jpg")
        if (output.isFile && output.length() > 0L) return output.toURI().toString()

        val imageSuffix = file.extension.lowercase()
        val bitmap = when {
            imageSuffix in setOf("jpg", "jpeg", "png", "webp") ->
                runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            else -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    runCatching { retriever.frameAtTime }.getOrNull()
                        ?: runCatching { retriever.embeddedPicture }.getOrNull()
                            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            }
        } ?: return null

        return runCatching {
            FileOutputStream(output).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, stream)
            }
            output.toURI().toString()
        }.getOrNull()
    }
}