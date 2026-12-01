package com.pulldock.data.download

import android.content.Context
import com.pulldock.core.storage.DownloadRootResolver
import com.pulldock.domain.download.repository.MediaStorageDirectory
import com.pulldock.domain.download.repository.StoragePreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves the download/extraction root: always shared `/PullDock` (default `files`). */
@Singleton
class MediaStorageDirectoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storagePreferences: StoragePreferencesRepository,
) : MediaStorageDirectory {

    override suspend fun downloadsDir(): String? =
        DownloadRootResolver.saveDir(context, storagePreferences.currentDownloadFolder()).absolutePath
}