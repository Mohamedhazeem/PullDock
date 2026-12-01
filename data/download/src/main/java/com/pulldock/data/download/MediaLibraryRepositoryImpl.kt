package com.pulldock.data.download

import android.content.Context
import com.pulldock.core.database.dao.LibraryItemDao
import com.pulldock.core.database.entity.LibraryItemEntity
import com.pulldock.core.model.DownloadType
import com.pulldock.core.storage.DownloadRootResolver
import com.pulldock.core.model.MediaKind
import com.pulldock.core.model.mediaKindOf
import com.pulldock.domain.download.model.DownloadTask
import com.pulldock.domain.download.repository.DownloadRepository
import com.pulldock.domain.download.repository.LibraryItem
import com.pulldock.domain.download.repository.LibraryQuery
import com.pulldock.domain.download.repository.LibrarySection
import com.pulldock.domain.download.repository.LibrarySort
import com.pulldock.domain.download.repository.MediaLibraryRepository
import com.pulldock.domain.download.repository.ReconcileReport
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Room-backed library (FR-042/FR-043, data-model.md §4.6). Files are checked against
 * the filesystem/MediaStore on reconciliation; missing files are marked unavailable
 * rather than deleted or presented as playable.
 */
@Singleton
class MediaLibraryRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: LibraryItemDao,
    private val downloadRepository: DownloadRepository,
) : MediaLibraryRepository {

    override fun observe(query: LibraryQuery): Flow<List<LibraryItem>> =
        dao.observeAll().map { entities ->
            entities
                .map(::toDomain)
                .filter { matchesSection(it, query.section) && matchesSearch(it, query.searchText) }
                .sortedWith(compare(query.sortBy))
        }

    override suspend fun get(itemId: String): LibraryItem? = dao.get(itemId)?.let(::toDomain)

    /** Records a finalized task output; called by the completion flow. */
    suspend fun record(
        task: DownloadTask,
        fileUri: String,
        thumbnailUri: String? = null,
        id: String? = null,
        title: String? = null,
        sizeBytes: Long? = null,
        groupId: String? = task.groupId,
    ) {
        val existing = dao.findByUri(fileUri)
        dao.upsert(
            LibraryItemEntity(
                id = existing?.id ?: id ?: task.id,
                fileUri = fileUri,
                type = task.type.name,
                title = title ?: task.displayName,
                sizeBytes = sizeBytes ?: task.totalBytes,
                resolution = task.resolution,
                durationSeconds = null,
                source = task.source.takeIf { it.length <= MAX_SOURCE_LENGTH }?.let(UriFileOps::sanitizeSource),
                completedAt = (task.completedAt ?: Instant.now()).toEpochMilli(),
                thumbnailUri = thumbnailUri,
                fileAvailable = true,
                sourceHash = task.sourceHash,
                groupId = groupId,
            ),
        )
    }

    override suspend fun findBySourceHash(hash: String): LibraryItem? =
        dao.findBySourceHash(hash)?.let(::toDomain)

    /**
     * Generate a thumbnail for an item that does not have one yet, off the main thread.
     * Called lazily by the Library while the item is visible — never during download or
     * completion — so completion stays fast and the UI never blocks on extraction.
     */
    override suspend fun ensureThumbnail(itemId: String) = withContext(Dispatchers.IO) {
        val entity = dao.get(itemId) ?: return@withContext
        if (entity.thumbnailUri != null || !entity.fileAvailable) return@withContext
        val uri = LazyThumbnailGenerator.generate(context, entity.fileUri, itemId) ?: return@withContext
        dao.updateThumbnail(itemId, uri)
    }

    override suspend fun addAudioItem(
        fileUri: String,
        title: String,
        sizeBytes: Long?,
        groupId: String?,
        sourceHash: String?,
        source: String?,
    ) {
        val existing = dao.findByUri(fileUri)
        dao.upsert(
            LibraryItemEntity(
                id = existing?.id ?: "audio-${fileUri.hashCode()}",
                fileUri = fileUri,
                type = com.pulldock.core.model.DownloadType.EXTRACTOR.name,
                title = title,
                sizeBytes = sizeBytes,
                resolution = null,
                durationSeconds = null,
                source = source?.takeIf { it.length <= MAX_SOURCE_LENGTH }?.let(UriFileOps::sanitizeSource),
                completedAt = Instant.now().toEpochMilli(),
                thumbnailUri = null,
                fileAvailable = true,
                sourceHash = sourceHash,
                groupId = groupId,
            ),
        )
    }

    /**
     * Marks records whose file no longer exists; never deletes them (FR-043).
     *
     * Before giving up on a missing file, try to relocate it: the user may have
     * moved downloads (e.g. out of a legacy `/PullDock/Downloads` sub-folder into
     * the `/PullDock` root). If a file with the same name (and, when known, the
     * same size) exists anywhere under the download root, the stored URI is updated
     * and the item becomes available again instead of showing as unavailable.
     */
    override suspend fun reconcile(): ReconcileReport {
        val items = dao.observeAll().first().map(::toDomain)
        val index = buildFileIndex(DownloadRootResolver.root(context))
        var missing = 0
        var ok = 0
        items.forEach { item ->
            if (UriFileOps.exists(context, item.fileUri)) {
                if (!item.fileAvailable) dao.setAvailable(item.id, true)
                ok++
                return@forEach
            }
            val relocated = index[fileName(item.fileUri)]
                ?.takeIf { it.isFile && (item.sizeBytes == null || it.length() == item.sizeBytes) }
                ?: index[fileName(item.fileUri)]?.takeIf { it.isFile }
            if (relocated != null) {
                dao.updateUri(item.id, relocated.toURI().toString(), true)
                ok++
            } else {
                if (item.fileAvailable) dao.setAvailable(item.id, false)
                missing++
            }
        }
        return ReconcileReport(missing = missing, orphaned = 0, ok = ok)
    }

    /** First file by name under the download root (shallowest match wins). */
    private fun buildFileIndex(root: File): Map<String, File> {
        val map = HashMap<String, File>()
        runCatching {
            root.walkTopDown().forEach { file ->
                if (file.isFile) map.putIfAbsent(file.name, file)
            }
        }
        return map
    }

    private fun fileName(uri: String): String = when {
        uri.startsWith("file://") ->
            runCatching { java.io.File(java.net.URI(uri)).name }.getOrNull()
        else -> uri.substringAfterLast('/').substringAfterLast('\\')
    } ?: ""

    override suspend fun delete(itemId: String, deleteFile: Boolean) {
        val item = dao.get(itemId) ?: return
        if (deleteFile) runCatching { UriFileOps.deleteUri(context, item.fileUri) }
        dao.delete(itemId)
        // The library row uses the download task id; remove the Home transfer too.
        runCatching { downloadRepository.removeTask(itemId, deleteFile) }
    }

    private fun toDomain(entity: LibraryItemEntity) = LibraryItem(
        id = entity.id,
        type = DownloadType.entries.firstOrNull { it.name == entity.type } ?: DownloadType.TORRENT,
        title = entity.title,
        fileUri = entity.fileUri,
        sizeBytes = entity.sizeBytes,
        resolution = entity.resolution,
        durationSeconds = entity.durationSeconds,
        source = entity.source,
        completedAt = Instant.ofEpochMilli(entity.completedAt),
        thumbnailUri = entity.thumbnailUri,
        fileAvailable = entity.fileAvailable,
        sourceHash = entity.sourceHash,
        groupId = entity.groupId,
    )

    private fun matchesSection(item: LibraryItem, section: LibrarySection): Boolean = when (section) {
        LibrarySection.ALL -> true
        LibrarySection.VIDEO -> mediaKindOf(item.fileUri) == MediaKind.VIDEO
        LibrarySection.AUDIO -> mediaKindOf(item.fileUri) == MediaKind.AUDIO
        LibrarySection.OTHER -> mediaKindOf(item.fileUri) !in setOf(MediaKind.VIDEO, MediaKind.AUDIO)
    }

    private fun matchesSearch(item: LibraryItem, search: String?): Boolean =
        search.isNullOrBlank() || item.title.contains(search.trim(), ignoreCase = true)

    private fun compare(sort: LibrarySort): Comparator<LibraryItem> = when (sort) {
        LibrarySort.NEWEST_FIRST -> compareByDescending { it.completedAt }
        LibrarySort.OLDEST_FIRST -> compareBy { it.completedAt }
        LibrarySort.TITLE_ASC -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        LibrarySort.TITLE_DESC -> compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title }
        LibrarySort.SIZE_DESC -> compareByDescending { it.sizeBytes ?: 0L }
    }

    companion object {
        private const val MAX_SOURCE_LENGTH = 4_096
    }
}
