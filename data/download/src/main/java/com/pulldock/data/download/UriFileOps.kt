package com.pulldock.data.download

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Filesystem/MediaStore URI operations shared by the download and library repositories.
 * Centralizes the `file`/`content` scheme handling and private-URL redaction so the two
 * repositories cannot drift apart.
 */
internal object UriFileOps {

    /** Never persist raw private URLs (data-model.md §4.7): keep only scheme/host. */
    fun sanitizeSource(source: String): String = runCatching {
        val uri = Uri.parse(source)
        if (uri.scheme == null) "<local>" else "${uri.scheme}://${uri.host ?: "<unknown>"}"
    }.getOrDefault("<local>")

    fun exists(context: Context, uriString: String): Boolean = try {
        val uri = Uri.parse(uriString)
        when (uri.scheme) {
            "file" -> File(uri.path ?: return false).exists()
            "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            // No scheme: a raw filesystem path (FileFinalizer stores target.path, not a
            // file:// URI). Treat it as a plain file so library items are not always
            // reported unavailable.
            else -> File(uriString).exists()
        }
    } catch (_: Exception) {
        false
    }

    fun deleteUri(context: Context, uriString: String): Boolean = try {
        val uri = Uri.parse(uriString)
        when (uri.scheme) {
            "file" -> File(uri.path ?: return false).delete()
            "content" -> android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
            else -> File(uriString).delete()
        }
    } catch (_: Exception) {
        false
    }
}