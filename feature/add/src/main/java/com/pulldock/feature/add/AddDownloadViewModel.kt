package com.pulldock.feature.add

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pulldock.core.model.AudioFormat
import com.pulldock.core.model.DownloadError
import com.pulldock.domain.download.model.StorageDestinationDefaults
import com.pulldock.domain.download.usecase.AddTorrent
import com.pulldock.domain.download.usecase.EnqueueDownload
import com.pulldock.domain.download.usecase.EnqueuePlaylist
import com.pulldock.domain.download.usecase.FetchAvailableFormats
import com.pulldock.domain.download.usecase.FormatFallback
import com.pulldock.domain.download.repository.MediaPreferencesRepository
import com.pulldock.domain.download.usecase.ResolveMediaUrl
import com.pulldock.domain.download.usecase.ResolvePlaylist
import com.pulldock.domain.download.usecase.UseCaseResult
import com.pulldock.domain.extractor.ExtractorResult
import com.pulldock.domain.extractor.model.MediaDescriptor
import com.pulldock.domain.extractor.model.MediaFormat
import com.pulldock.domain.extractor.model.PlaylistDescriptor
import com.pulldock.domain.torrent.model.TorrentSource
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The detected source kind for the entry field. */
enum class SourceKind { NONE, MAGNET, MEDIA_URL, UNSUPPORTED }

/** Add-download UI state (T044/T087): entry, detection, validation, format selection. */
data class AddDownloadUiState(
    val input: String = "",
    val sourceKind: SourceKind = SourceKind.NONE,
    val submitting: Boolean = false,
    /** Non-null when the current input failed typed validation (inline field error). */
    val inputError: DownloadError? = null,
    /** Resolved media source awaiting format selection (US3 scenarios 1-2). */
    val resolvedDescriptor: MediaDescriptor? = null,
    /** Available formats for the resolved descriptor; typed-empty renders an error. */
    val formats: List<MediaFormat> = emptyList(),
    val selectedFormat: MediaFormat? = null,
    /** Whether the format sheet is open (kept true after accidental dismiss until enqueue). */
    val sheetOpen: Boolean = false,
    /** Flow-level failure (network/runtime) rendered as a full error state. */
    val failedError: DownloadError? = null,
    /** Resolved playlist awaiting per-entry selection; null for single media. */
    val playlist: PlaylistDescriptor? = null,
    /** Indexes of the playlist entries the user chose to download. */
    val selectedPlaylistIndexes: Set<Int> = emptySet(),
    /** Entries resolved so far while enqueuing a playlist (null when idle). */
    val playlistResolving: Int? = null,
    /** Total entries being enqueued for the current playlist. */
    val playlistTotal: Int = 0,
)

/** One-shot add-flow events. */
sealed interface AddDownloadEvent {
    /** Torrent task created and queued. */
    data object TorrentAdded : AddDownloadEvent

    /** Media task created and queued for the chosen format. */
    data object MediaEnqueued : AddDownloadEvent

    /** Group of playlist tasks created and queued. */
    data object PlaylistEnqueued : AddDownloadEvent
}

/**
 * Add-download flow (FR-001/FR-002, US2/US3 entry). Classifies the input, validates
 * typed, enqueues torrent tasks, and drives media resolution, format selection, and
 * enqueue. No fake success: failures surface typed; media tasks only exist after a
 * real descriptor and an explicit format choice.
 */
@HiltViewModel
class AddDownloadViewModel @Inject constructor(
    private val addTorrent: AddTorrent,
    private val resolveMediaUrl: ResolveMediaUrl,
    private val fetchAvailableFormats: FetchAvailableFormats,
    private val enqueueDownload: EnqueueDownload,
    private val resolvePlaylist: ResolvePlaylist,
    private val enqueuePlaylist: EnqueuePlaylist,
    private val mediaPreferences: MediaPreferencesRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AddDownloadUiState())
    val uiState: StateFlow<AddDownloadUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<AddDownloadEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<AddDownloadEvent> = _events.asSharedFlow()

    init {
        // A magnet/file opened from another app arrives as a navigation argument (FR-001).
        when (val source = savedStateHandle.get<String>("source")) {
            null -> Unit
            else -> if (source.startsWith("magnet:", ignoreCase = true)) {
                onInputChanged(source)
            } else if (source.startsWith("content://", ignoreCase = true) || source.startsWith("file://", ignoreCase = true)) {
                onTorrentFilePicked(source)
            } else {
                onInputChanged(source)
            }
        }
    }

    /** Updates the entry and re-classifies; errors and stale resolved formats clear on edit. */
    fun onInputChanged(value: String) {
        _uiState.update {
            it.copy(
                input = value,
                sourceKind = classify(value),
                inputError = null,
                failedError = null,
                resolvedDescriptor = null,
                formats = emptyList(),
                selectedFormat = null,
                playlist = null,
                selectedPlaylistIndexes = emptySet(),
            )
        }
    }

    /** Submits the current input; duplicate/malformed sources surface typed errors. */
    fun submit() {
        val state = _uiState.value
        if (state.submitting) return
        val trimmed = state.input.trim()
        when (classify(trimmed)) {
            SourceKind.NONE, SourceKind.UNSUPPORTED -> _uiState.update {
                it.copy(inputError = DownloadError.Input(DownloadError.InputReason.UNSUPPORTED_SCHEME))
            }
            SourceKind.MAGNET -> submitTorrent(trimmed)
            SourceKind.MEDIA_URL -> submitMedia(trimmed)
        }
    }

    /** Selects a format (remembered for the download, US3 scenario 2). */
    fun selectFormat(format: MediaFormat) {
        _uiState.update { it.copy(selectedFormat = format) }
    }

    /** Toggles one playlist entry's selection. */
    fun togglePlaylistEntry(index: Int) {
        _uiState.update {
            val next = it.selectedPlaylistIndexes.toMutableSet().apply {
                if (!add(index)) remove(index)
            }
            it.copy(selectedPlaylistIndexes = next)
        }
    }

    /** Enqueues the chosen playlist entries as one group; duplicates fail typed. */
    fun confirmPlaylist() {
        val state = _uiState.value
        val playlist = state.playlist ?: return
        val selected = playlist.entries.filter { it.index in state.selectedPlaylistIndexes }
        if (selected.isEmpty()) return
        _uiState.update {
            it.copy(
                submitting = true,
                failedError = null,
                playlistResolving = 0,
                playlistTotal = selected.size,
            )
        }
        viewModelScope.launch {
            try {
                when (val result = enqueuePlaylist(
                    playlist = playlist,
                    entries = selected,
                    destination = StorageDestinationDefaults.appSpecific(),
                    onProgress = { done, total ->
                        _uiState.update { it.copy(playlistResolving = done, playlistTotal = total) }
                    },
                )) {
                    is UseCaseResult.Success -> {
                        _uiState.update { AddDownloadUiState() }
                        _events.tryEmit(AddDownloadEvent.PlaylistEnqueued)
                    }
                    is UseCaseResult.Failure -> _uiState.update { it.copy(inputError = result.error) }
                }
            } finally {
                _uiState.update { it.copy(submitting = false) }
            }
        }
    }

    /** Dismisses the playlist sheet; the user can edit the URL instead. */
    fun dismissPlaylist() {
        _uiState.update { it.copy(playlist = null, selectedPlaylistIndexes = emptySet()) }
    }

    /** Closes the format sheet but keeps the resolved formats so it can be reopened. */
    fun dismissSheet() {
        _uiState.update { it.copy(sheetOpen = false) }
    }

    /** Reopens the format sheet for the already-resolved source (no re-resolution). */
    fun reopenSheet() {
        if (_uiState.value.resolvedDescriptor != null) {
            _uiState.update { it.copy(sheetOpen = true) }
        }
    }

    /** Enqueues the media download for the chosen format; duplicates fail typed. */
    fun enqueueMedia() {
        val descriptor = _uiState.value.resolvedDescriptor ?: return
        val format = _uiState.value.selectedFormat ?: return
        _uiState.update { it.copy(submitting = true, failedError = null) }
        viewModelScope.launch {
            try {
                when (val result = enqueueDownload(descriptor, format, StorageDestinationDefaults.appSpecific())) {
                    is UseCaseResult.Success -> {
                        _uiState.update { AddDownloadUiState() }
                        _events.tryEmit(AddDownloadEvent.MediaEnqueued)
                    }
                    is UseCaseResult.Failure -> _uiState.update { it.copy(inputError = result.error) }
                }
            } finally {
                _uiState.update { it.copy(submitting = false) }
            }
        }
    }

    /** Submits a `.torrent` document picked via SAF (T065, FR-001). */
    fun onTorrentFilePicked(uri: String) {
        if (_uiState.value.submitting) return
        _uiState.update { it.copy(submitting = true, inputError = null, failedError = null) }
        viewModelScope.launch {
            try {
                when (val result = addTorrent(TorrentSource(TorrentSource.Kind.TORRENT_URI, uri), StorageDestinationDefaults.appSpecific())) {
                    is UseCaseResult.Success -> _events.tryEmit(AddDownloadEvent.TorrentAdded)
                    is UseCaseResult.Failure -> _uiState.update { it.copy(inputError = result.error) }
                }
            } finally {
                _uiState.update { it.copy(submitting = false) }
            }
        }
    }

    /** Dismisses the resolved-media sheet; the user can edit the URL instead. */
    fun dismissResolved() {
        _uiState.update { it.copy(resolvedDescriptor = null, formats = emptyList(), selectedFormat = null) }
    }

    private fun submitTorrent(magnet: String) {
        _uiState.update { it.copy(submitting = true, inputError = null, failedError = null) }
        viewModelScope.launch {
            try {
                when (val result = addTorrent(TorrentSource(TorrentSource.Kind.MAGNET, magnet), StorageDestinationDefaults.appSpecific())) {
                    is UseCaseResult.Success -> _events.tryEmit(AddDownloadEvent.TorrentAdded)
                    is UseCaseResult.Failure -> _uiState.update { it.copy(inputError = result.error) }
                }
            } finally {
                _uiState.update { it.copy(submitting = false) }
            }
        }
    }

    private fun submitMedia(url: String) {
        _uiState.update {
            it.copy(
                submitting = true,
                inputError = null,
                failedError = null,
                resolvedDescriptor = null,
                formats = emptyList(),
                selectedFormat = null,
                playlist = null,
                selectedPlaylistIndexes = emptySet(),
            )
        }
        viewModelScope.launch {
            try {
                // A playlist URL resolves to a selectable entry list; anything else
                // (single video, or a provider without playlist support) falls back to
                // the single-video resolution path.
                when (val playlistResult = resolvePlaylist(url)) {
                    is ExtractorResult.Success -> {
                        val playlist = playlistResult.value
                        if (_uiState.value.input.trim() == url) {
                            _uiState.update {
                                it.copy(
                                    playlist = playlist,
                                    selectedPlaylistIndexes = playlist.entries.map { entry -> entry.index }.toSet(),
                                )
                            }
                        }
                    }
                    is ExtractorResult.Failure -> when (val result = resolveMediaUrl(url)) {
                        is ExtractorResult.Success -> {
                            if (_uiState.value.input.trim() == url) loadFormats(result.value)
                        }
                        is ExtractorResult.Failure -> _uiState.update { it.copy(failedError = result.error) }
                    }
                }
            } finally {
                _uiState.update { it.copy(submitting = false) }
            }
        }
    }

    /** Loads formats for the resolved descriptor; typed-empty is surfaced, not faked. */
    private suspend fun loadFormats(descriptor: MediaDescriptor) {
        when (val formatsResult = fetchAvailableFormats(descriptor)) {
            is ExtractorResult.Success -> {
                val formats = formatsResult.value
                val videoFormats = formats.filter { it.videoCodec != null || it.mergeRequired }
                val nativeAudio = formats.filter { it.videoCodec == null && it.audioCodec != null }
                val recommended = FormatFallback.select(videoFormats, mediaPreferences.currentDefaultQuality())
                // Audio-only targets (MP3 default, plus M4A/Opus/OGG/WAV) derived from the
                // native audio stream if present, else from the recommended muxed video.
                val audioSourceId = nativeAudio.firstOrNull()?.id
                    ?: recommended?.id
                    ?: videoFormats.firstOrNull()?.id
                val audioFormats = if (audioSourceId != null) {
                    AudioFormat.entries.map { target ->
                        MediaFormat(
                            id = "audio:${target.id}:$audioSourceId",
                            resolution = "Audio",
                            container = target.extension,
                            videoCodec = null,
                            audioCodec = target.id,
                            estimatedBytes = null,
                            mergeRequired = false,
                            processingEstimateSeconds = null,
                        )
                    }
                } else {
                    emptyList()
                }
                // A real GIF source (direct .gif URL, or a provider that offers a GIF)
                // gets an explicit "GIF" option in the video section. No conversion: the
                // bytes are downloaded as-is with a .gif extension.
                val isGif = descriptor.sourceUrl.endsWith(".gif", true) ||
                    descriptor.title.endsWith(".gif", true) ||
                    formats.any { it.container.equals("gif", true) }
                val gifSourceId = recommended?.id ?: videoFormats.firstOrNull()?.id
                val gifFormats = if (isGif && gifSourceId != null) {
                    listOf(
                        MediaFormat(
                            id = "gif:$gifSourceId",
                            resolution = "GIF",
                            container = "gif",
                            videoCodec = "gif",
                            audioCodec = null,
                            estimatedBytes = null,
                            mergeRequired = false,
                            processingEstimateSeconds = null,
                        ),
                    )
                } else {
                    emptyList()
                }
                val all = videoFormats + gifFormats + audioFormats
                _uiState.update {
                    it.copy(
                        resolvedDescriptor = descriptor,
                        formats = all,
                        selectedFormat = recommended ?: all.firstOrNull(),
                        sheetOpen = true,
                    )
                }
            }
            is ExtractorResult.Failure -> _uiState.update { it.copy(failedError = formatsResult.error) }
        }
    }

    /** Input classification: magnet scheme beats URL checks; anything else unsupported. */
    private fun classify(value: String): SourceKind {
        val trimmed = value.trim()
        return when {
            trimmed.startsWith("magnet:", ignoreCase = true) -> SourceKind.MAGNET
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> SourceKind.MEDIA_URL
            trimmed.isBlank() -> SourceKind.NONE
            else -> SourceKind.UNSUPPORTED
        }
    }
}
