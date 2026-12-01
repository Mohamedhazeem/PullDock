package com.pulldock.core.storage

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Single source of truth for where downloads are written and where they are
 * finalized from.
 *
 * The torrent/media engine and the completion finalizer MUST resolve the same
 * root. If they disagree, a finished transfer is written under one directory and
 * looked for under another, so it never verifies, never becomes COMPLETED, and
 * never reaches the library (the progress bar sits at 100% forever).
 *
 * Downloads always live on shared storage under `/PullDock` — never in the
 * app-private `Android/data/<pkg>/files` tree. The default location is the root
 * itself (`/PullDock`, holding every downloaded file and torrent folder); a
 * user-selected custom folder becomes a sub-directory (`/PullDock/<custom>`).
 */
object DownloadRootResolver {

    /** The base download root: shared `/PullDock` (created if missing). */
    fun root(context: Context): File {
        val shared = File(Environment.getExternalStorageDirectory(), "PullDock")
        shared.mkdirs()
        return shared
    }

    /**
     * The directory transfers are saved into and finalized from: `/PullDock` by
     * default, or `/PullDock/<folder>` for a custom folder.
     */
    fun saveDir(context: Context, folder: String?): File {
        val root = root(context)
        val sub = folder?.trim()?.takeIf { it.isNotEmpty() } ?: return root
        return File(root, sub).apply { mkdirs() }
    }
}