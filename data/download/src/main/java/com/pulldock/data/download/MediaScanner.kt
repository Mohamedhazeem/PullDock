package com.pulldock.data.download

import android.content.Context
import android.media.MediaScannerConnection

/**
 * Fire-and-forget MediaStore scan so a published file shows up in the gallery and
 * other media apps. [MediaScannerConnection.scanFile] queues the work off the caller's
 * thread, so it never blocks completion.
 */
object MediaScanner {
    fun scan(context: Context, path: String) {
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), null, null) }
    }
}