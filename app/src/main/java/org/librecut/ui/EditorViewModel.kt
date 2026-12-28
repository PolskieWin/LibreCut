package org.librecut.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.librecut.ai.AiCutoutEngine
import org.librecut.ai.AiModelId
import org.librecut.ai.AiModelManager
import org.librecut.ai.AutoCaptionEngine
import org.librecut.ai.AutoEnhanceEngine
import org.librecut.media.AudioAnalysisEngine
import org.librecut.media.ExportEngine
import org.librecut.media.ExportResult
import org.librecut.media.SafMediaStore
import org.librecut.media.ThumbnailExtractor
import org.librecut.media.VoiceoverRecorder
import org.librecut.nativecore.AspectRatio
import org.librecut.nativecore.AudioConfig
import org.librecut.nativecore.CanvasBackground
import org.librecut.nativecore.ChromaKeyConfig
import org.librecut.nativecore.Clip
import org.librecut.nativecore.ClipAnimation
import org.librecut.nativecore.ColorGrading
import org.librecut.nativecore.EasingCurve
import org.librecut.nativecore.ExportOptions
import org.librecut.nativecore.GpuProbeReport
import org.librecut.nativecore.Keyframe
import org.librecut.nativecore.KeyframeProperty
import org.librecut.nativecore.LosslessReport
import org.librecut.nativecore.LutMeta
import org.librecut.nativecore.MaskConfig
import org.librecut.nativecore.NativeCore
import org.librecut.nativecore.Project
import org.librecut.nativecore.ProjectSummary
import org.librecut.nativecore.SpeedConfig
import org.librecut.nativecore.StickerConfig
import org.librecut.nativecore.TextConfig
import org.librecut.nativecore.ThemePrefs
import org.librecut.nativecore.TrackKind
import org.librecut.nativecore.Transform
import org.librecut.nativecore.Transition
import org.librecut.nativecore.VideoEffect
import java.util.UUID

sealed interface ActiveSheet {
    data object None : ActiveSheet
    data object Speed : ActiveSheet
    data object Adjust : ActiveSheet
    data object Filters : ActiveSheet
    data object Effects : ActiveSheet
    data object Transition : ActiveSheet
    data object Mask : ActiveSheet
    data object Chroma : ActiveSheet
    data object Transform : ActiveSheet
    data object Animation : ActiveSheet
    data object AiTools : ActiveSheet
    data object Text : ActiveSheet
    data object Sticker : ActiveSheet
    data object Audio : ActiveSheet
    data object Keyframe : ActiveSheet
    data object Canvas : ActiveSheet
    data object Export : ActiveSheet
    data object Settings : ActiveSheet
}

data class ExportUiState(
    val running: Boolean = false,
    val progress: Float = 0f,
    val status: String = "",
    val result: ExportResult? = null,
    val error: String? = null,
)

data class AiUiState(
    val whisperInstalled: Boolean = false,
    val modnetInstalled: Boolean = false,
    val downloadingModel: AiModelId? = null,
    val downloadProgress: Float = 0f,
    val captionRunning: Boolean = false,
    val captionStatus: String = "",
    val cutoutMatte: Bitmap? = null,
)

data class EditorUiState(
    val isLoadingProjects: Boolean = true,
    val projects: List<ProjectSummary> = emptyList(),
    val projectThumbs: Map<String, String> = emptyMap(),
    val activeProject: Project? = null,
    val selectedClipId: String? = null,
    val playheadUs: Long = 0L,
    val isPlaying: Boolean = false,
    val isRecordingVoiceover: Boolean = false,
    val timelineZoomPxPerSec: Float = 72f,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val losslessReport: LosslessReport = LosslessReport(),
    val gpuReport: GpuProbeReport = GpuProbeReport(),
    val builtinLuts: List<LutMeta> = listOf(LutMeta("none", "Original")),
    val waveforms: Map<String, List<Float>> = emptyMap(),
    val activeSheet: ActiveSheet = ActiveSheet.None,
    val exportState: ExportUiState = ExportUiState(),
    val aiState: AiUiState = AiUiState(),
    val themePrefs: ThemePrefs = ThemePrefs(),
    val message: String? = null,
    val isBusy: Boolean = false,
    val nativeLoaded: Boolean = true,
) {
    val selectedClip: Clip?
        get() = activeProject?.tracks?.flatMap { it.clips }?.firstOrNull { it.id == selectedClipId }
}

class EditorViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("librecut_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        EditorUiState(
            nativeLoaded = NativeCore.isLoaded,
            themePrefs = ThemePrefs(
                darkTheme = prefs.getBoolean("dark_theme", true),
                dynamicColor = prefs.getBoolean("dynamic_color", false),
                amoledBlack = prefs.getBoolean("amoled_black", false),
            ),
            aiState = AiUiState(
                whisperInstalled = AiModelManager.isInstalled(application, AiModelId.WHISPER_TINY),
                modnetInstalled = AiModelManager.isInstalled(application, AiModelId.MODNET_CUTOUT),
            ),
        ),
    )
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private val voiceoverRecorder = VoiceoverRecorder(application)
    private var pendingUndoBaseline: Project? = null
    private var playbackJob: Job? = null
    private var saveJob: Job? = null
    private var analyzeJob: Job? = null
    private var cutoutJob: Job? = null

    init {
        refreshDiagnostics()
        refreshProjects(cleanupOrphans = true)
    }

    private fun refreshDiagnostics() {
        viewModelScope.launch(Dispatchers.Default) {
            val gpu = NativeCore.safeProbeGpu()
            val luts = NativeCore.safeListLuts()
            _state.update { it.copy(gpuReport = gpu, builtinLuts = luts, nativeLoaded = NativeCore.isLoaded) }
        }
    }

    fun refreshAiModels() {
        val app = getApplication<Application>()
        _state.update {
            it.copy(
                aiState = it.aiState.copy(
                    whisperInstalled = AiModelManager.isInstalled(app, AiModelId.WHISPER_TINY),
                    modnetInstalled = AiModelManager.isInstalled(app, AiModelId.MODNET_CUTOUT),
                ),
            )
        }
    }

    fun refreshProjects(cleanupOrphans: Boolean = false) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            val list = if (NativeCore.isLoaded) {
                runCatching { NativeCore.json.decodeFromString<List<ProjectSummary>>(NativeCore.listProjects(dir)) }
                    .getOrDefault(emptyList())
            } else emptyList()
            val thumbs = mutableMapOf<String, String>()
            val referenced = mutableSetOf<String>()
            if (NativeCore.isLoaded) {
                list.forEach { summary ->
                    runCatching {
                        val p = NativeCore.json.decodeFromString<Project>(NativeCore.loadProject(dir, summary.id))
                        p.tracks.flatMap { it.clips }.forEach { c ->
                            if (c.sourcePath.isNotBlank()) referenced.add(c.sourcePath)
                        }
                        val firstPath = p.tracks.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips?.firstOrNull()?.sourcePath
                        if (!firstPath.isNullOrBlank()) thumbs[summary.id] = firstPath
                    }
                }
            }
            if (cleanupOrphans) {
                _state.value.activeProject?.tracks?.flatMap { it.clips }?.forEach {
                    if (it.sourcePath.isNotBlank()) referenced.add(it.sourcePath)
                }
                SafMediaStore.cleanupUnusedCache(getApplication(), referenced)
            }
            _state.update { it.copy(projects = list, projectThumbs = thumbs, isLoadingProjects = false) }
        }
    }

    fun createProject(name: String = "Untitled cut", saveImmediately: Boolean = true): Project {
        val now = System.currentTimeMillis()
        val id = "proj_${UUID.randomUUID().toString().take(8)}"
        val project = Project(id = id, name = name, createdAtMs = now, updatedAtMs = now)
        undoStack.clear(); redoStack.clear(); pendingUndoBaseline = null
        _state.update {
            it.copy(
                activeProject = project,
                selectedClipId = null,
                playheadUs = 0L,
                isPlaying = false,
                waveforms = emptyMap(),
                exportState = ExportUiState(),
                canUndo = false,
                canRedo = false,
                activeSheet = ActiveSheet.None,
                aiState = it.aiState.copy(cutoutMatte = null),
            )
        }
        if (saveImmediately) persistProjectDebounced(project)
        updateLosslessReportDebounced(project)
        return project
    }

    fun startQuickCutWithUri(uri: Uri) {
        createProject(name = "Quick cut", saveImmediately = false)
        importVideoUri(uri, asOverlay = false)
    }

    fun openProject(id: String) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch {
            if (!NativeCore.isLoaded) {
                _state.update { it.copy(message = "Native engine unavailable") }
                return@launch
            }
            val loaded = withContext(Dispatchers.IO) {
                runCatching { NativeCore.json.decodeFromString<Project>(NativeCore.loadProject(dir, id)) }.getOrNull()
            }
            if (loaded == null) {
                _state.update { it.copy(message = "Failed to open project") }
                return@launch
            }
            // Mutate undo stacks strictly on Main thread.
            undoStack.clear(); redoStack.clear(); pendingUndoBaseline = null
            _state.update {
                it.copy(
                    activeProject = loaded,
                    selectedClipId = loaded.tracks.firstOrNull { t -> t.kind == TrackKind.MAIN_VIDEO }?.clips?.firstOrNull()?.id,
                    playheadUs = 0L,
                    isPlaying = false,
                    waveforms = emptyMap(),
                    exportState = ExportUiState(),
                    canUndo = false,
                    canRedo = false,
                    activeSheet = ActiveSheet.None,
                    aiState = it.aiState.copy(cutoutMatte = null),
                )
            }
            updateLosslessReportDebounced(loaded)
        }
    }

    fun renameProject(id: String, newName: String) {
        val trimmed = newName.trim().ifBlank { return }
        if (_state.value.activeProject?.id == id) {
            mutateProject { it.copy(name = trimmed) }
            return
        }
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            if (!NativeCore.isLoaded) return@launch
            runCatching {
                val p = NativeCore.json.decodeFromString<Project>(NativeCore.loadProject(dir, id))
                NativeCore.saveProject(dir, NativeCore.json.encodeToString(p.copy(name = trimmed, updatedAtMs = System.currentTimeMillis())))
            }
            refreshProjects()
        }
    }

    fun deleteProject(id: String) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            if (NativeCore.isLoaded) NativeCore.deleteProject(dir, id)
            refreshProjects(cleanupOrphans = true)
        }
    }

    fun closeEditor() {
        pausePlayback()
        if (_state.value.isRecordingVoiceover) stopVoiceover()
        _state.value.activeProject?.let { saveProjectNow(it) }
        _state.update {
            it.copy(
                activeProject = null,
                activeSheet = ActiveSheet.None,
                selectedClipId = null,
                waveforms = emptyMap(),
                exportState = ExportUiState(),
                aiState = it.aiState.copy(cutoutMatte = null),
            )
        }
        refreshProjects()
    }

    fun importVideoUri(uri: Uri, asOverlay: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, message = "Importing video") }
            val result = withContext(Dispatchers.IO) {
                runCatching { SafMediaStore.importMedia(getApplication(), uri) }
            }
            result.onFailure { err ->
                _state.update { it.copy(isBusy = false, message = err.message ?: "Import failed") }
                return@launch
            }
            val media = result.getOrThrow()
            val clipId = "clip_${UUID.randomUUID().toString().take(8)}"
            val kind = if (asOverlay) TrackKind.OVERLAY else TrackKind.MAIN_VIDEO
            val isFirstMainClip = kind == TrackKind.MAIN_VIDEO &&
                _state.value.activeProject?.tracks?.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips.isNullOrEmpty()

            mutateProject { proj ->
                val targetTrack = proj.tracks.firstOrNull { it.kind == kind } ?: return@mutateProject proj
                val startUs = if (kind == TrackKind.MAIN_VIDEO) targetTrack.clips.sumOf { it.durationUs } else _state.value.playheadUs
                val newClip = Clip(
                    id = clipId,
                    sourceUri = media.uriString,
                    sourcePath = media.localPath,
                    sourceName = media.displayName,
                    timelineStartUs = startUs,
                    sourceInUs = 0L,
                    sourceOutUs = media.durationUs,
                    sourceDurationUs = media.durationUs,
                    sourceWidth = media.width,
                    sourceHeight = media.height,
                    rotationDeg = media.rotationDeg,
                )
                val updatedTracks = proj.tracks.map { t -> if (t.kind == kind) t.copy(clips = t.clips + newClip) else t }
                val base = if (isFirstMainClip) {
                    val ar = if (media.width > media.height) AspectRatio.LANDSCAPE_16_9 else AspectRatio.PORTRAIT_9_16
                    proj.copy(tracks = updatedTracks, aspectRatio = ar)
                } else proj.copy(tracks = updatedTracks)
                repackMain(base)
            }
            _state.update {
                it.copy(
                    isBusy = false,
                    selectedClipId = clipId,
                    playheadUs = if (isFirstMainClip) 0L else it.playheadUs,
                    message = null,
                )
            }

            if (media.hasAudio) {
                launch {
                    val (peaks, beats) = AudioAnalysisEngine.analyzeClipAudio(media.localPath)
                    if (peaks.isNotEmpty()) _state.update { it.copy(waveforms = it.waveforms + (clipId to peaks)) }
                    if (beats.isNotEmpty()) mutateClipQuiet(clipId) { c -> c.copy(audio = c.audio.copy(beatMarkersUs = beats)) }
                }
            }
        }
    }

    fun importAudioUri(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, message = "Importing audio") }
            val result = withContext(Dispatchers.IO) { runCatching { SafMediaStore.importMedia(getApplication(), uri) } }
            result.onFailure { err ->
                _state.update { it.copy(isBusy = false, message = err.message ?: "Audio import failed") }
                return@launch
            }
            val media = result.getOrThrow()
            addLocalAudioFile(media.localPath, media.displayName, media.durationUs, media.uriString)
            _state.update { it.copy(isBusy = false, message = null) }
        }
    }

    private fun addLocalAudioFile(path: String, name: String, durationUs: Long, uri: String = "") {
        val clipId = "aud_${UUID.randomUUID().toString().take(8)}"
        mutateProject { proj ->
            val newClip = Clip(
                id = clipId,
                sourceUri = uri,
                sourcePath = path,
                sourceName = name,
                timelineStartUs = _state.value.playheadUs,
                sourceInUs = 0L,
                sourceOutUs = durationUs,
                sourceDurationUs = durationUs,
            )
            proj.copy(tracks = proj.tracks.map { t -> if (t.kind == TrackKind.AUDIO) t.copy(clips = t.clips + newClip) else t })
        }
        _state.update { it.copy(selectedClipId = clipId) }
        viewModelScope.launch {
            val (peaks, beats) = AudioAnalysisEngine.analyzeClipAudio(path)
            if (peaks.isNotEmpty()) _state.update { it.copy(waveforms = it.waveforms + (clipId to peaks)) }
            if (beats.isNotEmpty()) mutateClipQuiet(clipId) { c -> c.copy(audio = c.audio.copy(beatMarkersUs = beats)) }
        }
    }

    fun startVoiceover() {
        runCatching {
            voiceoverRecorder.start()
            _state.update { it.copy(isRecordingVoiceover = true, message = "Recording voiceover") }
        }.onFailure { err ->
            _state.update { it.copy(message = err.message ?: "Microphone permission required") }
        }
    }

    fun stopVoiceover() {
        val res = voiceoverRecorder.stop()
        _state.update { it.copy(isRecordingVoiceover = false) }
        if (res != null) {
            val (file, durUs) = res
            addLocalAudioFile(file.absolutePath, "Voiceover", durUs)
            _state.update { it.copy(message = "Voiceover added to Audio track") }
        }
    }

    fun selectClip(clipId: String?) {
        _state.update { it.copy(selectedClipId = clipId) }
        refreshCutoutMatteIfNeeded()
    }

    fun seekTo(us: Long) {
        val maxDur = _state.value.activeProject?.totalDurationUs ?: 0L
        _state.update { it.copy(playheadUs = us.coerceIn(0L, maxDur)) }
        refreshCutoutMatteIfNeeded()
    }

    fun setZoom(pxPerSec: Float) {
        _state.update { it.copy(timelineZoomPxPerSec = pxPerSec.coerceIn(28f, 240f)) }
    }

    fun togglePlayback() {
        if (_state.value.isPlaying) pausePlayback() else {
            val dur = _state.value.activeProject?.totalDurationUs ?: 0L
            if (dur <= 0L) return
            if (_state.value.playheadUs >= dur) seekTo(0L)
            _state.update { it.copy(isPlaying = true) }
            playbackJob = viewModelScope.launch {
                var lastMs = System.currentTimeMillis()
                while (_state.value.isPlaying) {
                    delay(16)
                    val now = System.currentTimeMillis()
                    val deltaUs = (now - lastMs) * 1000L
                    lastMs = now
                    val total = _state.value.activeProject?.totalDurationUs ?: 0L
                    val next = _state.value.playheadUs + deltaUs
                    if (next >= total) {
                        _state.update { it.copy(playheadUs = total, isPlaying = false) }
                    } else {
                        _state.update { it.copy(playheadUs = next) }
                    }
                }
            }
        }
    }

    fun pausePlayback() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(isPlaying = false) }
    }

    /** Delta-based trim reading live `_state.value` to avoid stale Compose pointerInput closures. */
    fun trimClipByDelta(clipId: String, leftDeltaPx: Float, rightDeltaPx: Float, pxPerSec: Float) {
        if (pxPerSec <= 0f) return
        val clip = _state.value.activeProject?.tracks?.flatMap { it.clips }?.firstOrNull { it.id == clipId } ?: return
        val dIn = ((leftDeltaPx / pxPerSec) * 1_000_000f * clip.speed.constantRate).toLong()
        val dOut = ((rightDeltaPx / pxPerSec) * 1_000_000f * clip.speed.constantRate).toLong()
        mutateClipPreview(clipId, repack = true) { c ->
            val maxDur = c.sourceDurationUs.coerceAtLeast(100_000L)
            val newIn = (c.sourceInUs + dIn).coerceIn(0L, c.sourceOutUs - 100_000L)
            val newOut = (c.sourceOutUs + dOut).coerceIn(newIn + 100_000L, maxDur)
            c.copy(sourceInUs = newIn, sourceOutUs = newOut)
        }
        clampPlayhead()
    }

    /** Delta-based monitor transform reading live `_state.value` (no snap-back stale closures). */
    fun applyTransformDelta(dxNorm: Float, dyNorm: Float, zoom: Float, rotDeg: Float) {
        val clip = _state.value.selectedClip ?: return
        mutateClipPreview(clip.id) { c ->
            val tr = c.transform
            c.copy(
                transform = tr.copy(
                    x = (tr.x + dxNorm * 2f).coerceIn(-2f, 2f),
                    y = (tr.y + dyNorm * 2f).coerceIn(-2f, 2f),
                    scale = (tr.scale * zoom).coerceIn(0.2f, 4f),
                    rotationDeg = tr.rotationDeg + rotDeg,
                ),
            )
        }
    }

    fun rotateSelected90() {
        val clip = _state.value.selectedClip ?: return
        mutateClip(clip.id) { c -> c.copy(transform = c.transform.copy(rotationDeg = (c.transform.rotationDeg + 90f) % 360f)) }
    }

    fun flipSelectedH() {
        val clip = _state.value.selectedClip ?: return
        mutateClip(clip.id) { c -> c.copy(transform = c.transform.copy(flipH = !c.transform.flipH)) }
    }

    fun flipSelectedV() {
        val clip = _state.value.selectedClip ?: return
        mutateClip(clip.id) { c -> c.copy(transform = c.transform.copy(flipV = !c.transform.flipV)) }
    }

    fun updateAnimation(anim: ClipAnimation) {
        val clip = _state.value.selectedClip ?: return
        mutateClipPreview(clip.id) { it.copy(animation = anim) }
    }

    fun splitAtPlayhead() {
        val proj = _state.value.activeProject ?: return
        val ph = _state.value.playheadUs
        val target = _state.value.selectedClip
            ?.takeIf { ph > it.timelineStartUs + 50_000L && ph < it.timelineEndUs - 50_000L }
            ?: proj.tracks.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips
                ?.firstOrNull { ph > it.timelineStartUs + 50_000L && ph < it.timelineEndUs - 50_000L }
        if (target == null) {
            _state.update { it.copy(message = "Move playhead inside a clip to split") }
            return
        }
        val rightId = "clip_${UUID.randomUUID().toString().take(8)}"
        val oldWave = _state.value.waveforms[target.id]
        mutateProject { p ->
            val localTl = ph - target.timelineStartUs
            val srcDelta = (localTl.toDouble() * target.speed.constantRate.coerceIn(0.1f, 100f)).toLong()
            val (left, right) = if (target.reversed) {
                val splitSrc = (target.sourceOutUs - srcDelta).coerceIn(target.sourceInUs + 50_000L, target.sourceOutUs - 50_000L)
                target.copy(sourceInUs = splitSrc, keyframes = target.keyframes.filter { it.timeUs <= localTl }) to
                    target.copy(id = rightId, sourceOutUs = splitSrc, timelineStartUs = ph, transitionIn = Transition(), keyframes = target.keyframes.filter { it.timeUs >= localTl }.map { it.copy(timeUs = it.timeUs - localTl) })
            } else {
                val splitSrc = (target.sourceInUs + srcDelta).coerceIn(target.sourceInUs + 50_000L, target.sourceOutUs - 50_000L)
                target.copy(sourceOutUs = splitSrc, keyframes = target.keyframes.filter { it.timeUs <= localTl }) to
                    target.copy(id = rightId, sourceInUs = splitSrc, timelineStartUs = ph, transitionIn = Transition(), keyframes = target.keyframes.filter { it.timeUs >= localTl }.map { it.copy(timeUs = it.timeUs - localTl) })
            }
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == target.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    copy[idx] = left
                    copy.add(idx + 1, right)
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        if (oldWave != null && oldWave.isNotEmpty() && target.durationUs > 0L) {
            val frac = ((ph - target.timelineStartUs).toFloat() / target.durationUs.toFloat()).coerceIn(0.05f, 0.95f)
            val splitIdx = (oldWave.size * frac).toInt().coerceIn(1, oldWave.size - 1)
            val map = _state.value.waveforms.toMutableMap()
            map[target.id] = oldWave.subList(0, splitIdx)
            map[rightId] = oldWave.subList(splitIdx, oldWave.size)
            _state.update { it.copy(waveforms = map) }
        }
        _state.update { it.copy(selectedClipId = rightId) }
    }

    fun deleteSelectedClip() {
        val id = _state.value.selectedClipId ?: return
        mutateProject { p -> repackMain(p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.filterNot { it.id == id }) })) }
        _state.update { it.copy(selectedClipId = null) }
        clampPlayhead()
    }

    fun duplicateSelectedClip() {
        val clip = _state.value.selectedClip ?: return
        val newId = "clip_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == clip.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    copy.add(idx + 1, clip.copy(id = newId, timelineStartUs = clip.timelineEndUs))
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        _state.value.waveforms[clip.id]?.let { w -> _state.update { it.copy(waveforms = it.waveforms + (newId to w)) } }
        _state.update { it.copy(selectedClipId = newId) }
    }

    fun toggleReverseSelected() {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(reversed = !it.reversed) }
    }

    fun insertFreezeFrame() {
        val clip = _state.value.selectedClip ?: return
        val ph = _state.value.playheadUs.coerceIn(clip.timelineStartUs, clip.timelineEndUs)
        val local = ph - clip.timelineStartUs
        val srcPt = (clip.sourceInUs + (local * clip.speed.constantRate).toLong()).coerceIn(clip.sourceInUs, clip.sourceOutUs)
        val frzId = "frz_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val frz = clip.copy(
                id = frzId,
                sourceInUs = srcPt,
                sourceOutUs = (srcPt + 2_000_000L).coerceAtMost(maxOf(srcPt + 2_000_000L, clip.sourceDurationUs)),
                isFreezeFrame = true,
                audio = clip.audio.copy(muted = true),
                transitionIn = Transition(),
            )
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == clip.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    val canSplit = local > 80_000L && local < clip.durationUs - 80_000L
                    if (canSplit) {
                        val rightId = "clip_${UUID.randomUUID().toString().take(8)}"
                        copy[idx] = clip.copy(sourceOutUs = srcPt)
                        copy.add(idx + 1, frz)
                        copy.add(idx + 2, clip.copy(id = rightId, sourceInUs = srcPt, transitionIn = Transition()))
                    } else {
                        copy.add(idx + 1, frz)
                    }
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        _state.update { it.copy(selectedClipId = frzId) }
    }

    fun extractAudioFromSelected() {
        val clip = _state.value.selectedClip ?: return
        if (clip.sourcePath.isBlank()) return
        val audId = "aud_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val extracted = clip.copy(id = audId, text = null, sticker = null, audio = clip.audio.copy(muted = false))
            p.copy(tracks = p.tracks.map { t ->
                when (t.kind) {
                    TrackKind.AUDIO -> t.copy(clips = t.clips + extracted)
                    else -> t.copy(clips = t.clips.map { c -> if (c.id == clip.id) c.copy(audio = c.audio.copy(muted = true)) else c })
                }
            })
        }
        _state.value.waveforms[clip.id]?.let { w -> _state.update { it.copy(waveforms = it.waveforms + (audId to w)) } }
        _state.update { it.copy(message = "Audio extracted to Audio track") }
    }

    // --- Offline AI Tools ---
    fun downloadAiModel(id: AiModelId) {
        if (_state.value.aiState.downloadingModel != null) return
        viewModelScope.launch {
            _state.update { it.copy(aiState = it.aiState.copy(downloadingModel = id, downloadProgress = 0f)) }
            runCatching {
                AiModelManager.downloadAndVerify(getApplication(), id) { p ->
                    _state.update { it.copy(aiState = it.aiState.copy(downloadProgress = p)) }
                }
            }.onSuccess {
                refreshAiModels()
                _state.update { it.copy(aiState = it.aiState.copy(downloadingModel = null), message = "${id.displayName} ready offline") }
            }.onFailure { err ->
                _state.update { it.copy(aiState = it.aiState.copy(downloadingModel = null), message = err.message ?: "Download failed") }
            }
        }
    }

    fun deleteAiModel(id: AiModelId) {
        AiModelManager.deleteModel(getApplication(), id)
        if (id == AiModelId.MODNET_CUTOUT) AiCutoutEngine.release()
        refreshAiModels()
        _state.update { it.copy(message = "Removed ${id.displayName}") }
    }

    fun runAutoCaptions(language: String = "auto") {
        val clip = _state.value.selectedClip ?: return
        if (_state.value.aiState.captionRunning) return
        viewModelScope.launch {
            _state.update { it.copy(aiState = it.aiState.copy(captionRunning = true, captionStatus = "Starting Whisper")) }
            runCatching {
                AutoCaptionEngine.generateCaptions(
                    context = getApplication(),
                    sourcePath = clip.sourcePath,
                    sourceInUs = clip.sourceInUs,
                    sourceOutUs = clip.sourceOutUs,
                    language = language,
                ) { st ->
                    _state.update { it.copy(aiState = it.aiState.copy(captionStatus = st)) }
                }
            }.onSuccess { entries ->
                if (entries.isEmpty()) {
                    _state.update { it.copy(aiState = it.aiState.copy(captionRunning = false), message = "No speech detected") }
                } else {
                    mutateProject { p ->
                        val offset = clip.timelineStartUs
                        val clips = entries.map { e ->
                            Clip(
                                id = "cap_${UUID.randomUUID().toString().take(6)}",
                                sourceName = e.text.take(20),
                                timelineStartUs = offset + e.startUs,
                                sourceInUs = 0L,
                                sourceOutUs = (e.endUs - e.startUs).coerceAtLeast(350_000L),
                                sourceDurationUs = (e.endUs - e.startUs).coerceAtLeast(350_000L),
                                text = TextConfig(text = e.text, sizeSp = 24f, colorArgb = 0xFFFFFFFFL, backgroundArgb = 0xCC0D0D0FL),
                            )
                        }
                        p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.TEXT) t.copy(clips = t.clips + clips) else t })
                    }
                    _state.update { it.copy(aiState = it.aiState.copy(captionRunning = false), message = "Generated ${entries.size} offline captions") }
                }
            }.onFailure { err ->
                _state.update { it.copy(aiState = it.aiState.copy(captionRunning = false), message = err.message ?: "Captioning failed") }
            }
        }
    }

    fun toggleAiCutout() {
        val clip = _state.value.selectedClip ?: return
        if (!AiModelManager.isInstalled(getApplication(), AiModelId.MODNET_CUTOUT)) {
            _state.update { it.copy(message = "Download MODNet (6.5 MB) first in AI tools") }
            return
        }
        mutateClip(clip.id) { it.copy(aiCutoutEnabled = !it.aiCutoutEnabled) }
        refreshCutoutMatteIfNeeded()
    }

    private fun refreshCutoutMatteIfNeeded() {
        val clip = _state.value.activeProject?.tracks?.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips
            ?.firstOrNull { _state.value.playheadUs in it.timelineStartUs..it.timelineEndUs }
        if (clip == null || !clip.aiCutoutEnabled || clip.sourcePath.isBlank()) {
            _state.update { it.copy(aiState = it.aiState.copy(cutoutMatte = null)) }
            return
        }
        cutoutJob?.cancel()
        cutoutJob = viewModelScope.launch {
            val local = (_state.value.playheadUs - clip.timelineStartUs).coerceAtLeast(0L)
            val srcUs = clip.sourceInUs + (local * clip.speed.constantRate).toLong()
            val bucket = (srcUs / 250_000L) * 250L
            val frame = ThumbnailExtractor.getThumbnail(clip.sourcePath, srcUs, maxEdgePx = 256) ?: return@launch
            val matte = AiCutoutEngine.computeMatte(getApplication(), "${clip.id}@$bucket", frame)
            _state.update { it.copy(aiState = it.aiState.copy(cutoutMatte = matte)) }
        }
    }

    fun runAutoEnhance() {
        val clip = _state.value.selectedClip ?: return
        if (clip.sourcePath.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true) }
            val grading = AutoEnhanceEngine.analyzeClip(clip.sourcePath, clip.sourceInUs + clip.rawSpanUs / 2)
            mutateClip(clip.id) { it.copy(colorGrading = grading) }
            _state.update { it.copy(isBusy = false, message = "Applied balanced color enhance") }
        }
    }

    fun runAutoBeatCut() {
        val clip = _state.value.selectedClip ?: return
        val beats = clip.audio.beatMarkersUs.filter { it in (clip.sourceInUs + 250_000L)..(clip.sourceOutUs - 250_000L) }.sorted()
        if (beats.isEmpty()) {
            _state.update { it.copy(message = "No strong beats detected in this clip") }
            return
        }
        mutateProject { p ->
            val bounds = listOf(clip.sourceInUs) + beats.take(12) + listOf(clip.sourceOutUs)
            val pieces = bounds.zipWithNext().mapIndexed { i, (s, e) ->
                clip.copy(id = if (i == 0) clip.id else "bc_${UUID.randomUUID().toString().take(6)}", sourceInUs = s, sourceOutUs = e, transitionIn = Transition())
            }
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == clip.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    copy.removeAt(idx)
                    copy.addAll(idx, pieces)
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        _state.update { it.copy(message = "Split clip into ${beats.take(12).size + 1} beat cuts") }
    }

    // --- Standard Editors ---
    fun addTextClip(cfg: TextConfig) {
        val id = "txt_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val clip = Clip(id = id, sourceName = cfg.text.take(24), timelineStartUs = _state.value.playheadUs, sourceInUs = 0L, sourceOutUs = 3_000_000L, sourceDurationUs = 3_000_000L, text = cfg)
            p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.TEXT) t.copy(clips = t.clips + clip) else t })
        }
        _state.update { it.copy(selectedClipId = id) }
    }

    fun updateTextClip(clipId: String, cfg: TextConfig) = mutateClip(clipId) { it.copy(sourceName = cfg.text.take(24), text = cfg) }

    fun addStickerClip(stickerId: String, label: String) {
        val id = "stk_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val clip = Clip(id = id, sourceName = label, timelineStartUs = _state.value.playheadUs, sourceInUs = 0L, sourceOutUs = 3_000_000L, sourceDurationUs = 3_000_000L, sticker = StickerConfig(stickerId, label))
            p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.STICKER) t.copy(clips = t.clips + clip) else t })
        }
        _state.update { it.copy(selectedClipId = id) }
    }

    fun importSrtText(raw: String) {
        val entries = NativeCore.safeParseSrt(raw)
        if (entries.isEmpty()) {
            _state.update { it.copy(message = "No valid SRT captions found") }
            return
        }
        mutateProject { p ->
            val clips = entries.map { e ->
                Clip(
                    id = "srt_${UUID.randomUUID().toString().take(6)}",
                    sourceName = e.text.take(20),
                    timelineStartUs = e.startUs,
                    sourceInUs = 0L,
                    sourceOutUs = (e.endUs - e.startUs).coerceAtLeast(300_000L),
                    sourceDurationUs = (e.endUs - e.startUs).coerceAtLeast(300_000L),
                    text = TextConfig(text = e.text, sizeSp = 22f, backgroundArgb = 0xAA111114L),
                )
            }
            p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.TEXT) t.copy(clips = t.clips + clips) else t })
        }
        _state.update { it.copy(message = "Imported ${entries.size} captions") }
    }

    fun addKeyframeAtPlayhead(property: KeyframeProperty = KeyframeProperty.SCALE) {
        val clip = _state.value.selectedClip ?: return
        val local = (_state.value.playheadUs - clip.timelineStartUs).coerceIn(0L, clip.durationUs)
        val value = when (property) {
            KeyframeProperty.SCALE -> clip.transform.scale
            KeyframeProperty.OPACITY -> clip.transform.opacity
            KeyframeProperty.ROTATION -> clip.transform.rotationDeg
            KeyframeProperty.X -> clip.transform.x
            KeyframeProperty.Y -> clip.transform.y
            KeyframeProperty.VOLUME -> clip.audio.volume
            KeyframeProperty.BRIGHTNESS -> clip.colorGrading.brightness
            KeyframeProperty.CONTRAST -> clip.colorGrading.contrast
            KeyframeProperty.SATURATION -> clip.colorGrading.saturation
        }
        mutateClip(clip.id) { c ->
            val kf = Keyframe(id = "kf_${UUID.randomUUID().toString().take(6)}", property = property, timeUs = local, value = value, easing = EasingCurve("ease_in_out"))
            c.copy(keyframes = (c.keyframes.filterNot { it.property == property && kotlin.math.abs(it.timeUs - local) < 25_000L } + kf).sortedBy { it.timeUs })
        }
        _state.update { it.copy(message = "Keyframe added (${property.name.lowercase()})") }
    }

    fun deleteKeyframe(clipId: String, keyframeId: String) = mutateClip(clipId) { c -> c.copy(keyframes = c.keyframes.filterNot { it.id == keyframeId }) }
    fun updateSpeed(speed: SpeedConfig) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id, repack = true) { it.copy(speed = speed) }; clampPlayhead() }
    fun updateColorGrading(grading: ColorGrading) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(colorGrading = grading) } }
    fun updateEffect(effect: VideoEffect) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(effect = effect) } }
    fun updateTransition(transition: Transition) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(transitionIn = transition) } }
    fun updateMask(mask: MaskConfig) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(mask = mask) } }
    fun updateChromaKey(ck: ChromaKeyConfig) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(chromaKey = ck) } }
    fun updateAudio(audio: AudioConfig) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(audio = audio) } }
    fun updateTransform(transform: Transform) { val id = _state.value.selectedClipId ?: return; mutateClipPreview(id) { it.copy(transform = transform) } }
    fun updateAspectRatio(ratio: AspectRatio) = mutateProject { it.copy(aspectRatio = ratio) }
    fun updateBackground(bg: CanvasBackground) = mutateProject { it.copy(background = bg) }
    fun updateFps(fps: Int) = mutateProject { it.copy(fps = fps.coerceIn(24, 60)) }
    fun toggleTrackMute(trackId: String) = mutateProject { p -> p.copy(tracks = p.tracks.map { t -> if (t.id == trackId) t.copy(muted = !t.muted) else t }) }

    fun updateThemePrefs(prefsObj: ThemePrefs) {
        prefs.edit()
            .putBoolean("dark_theme", prefsObj.darkTheme)
            .putBoolean("dynamic_color", prefsObj.dynamicColor)
            .putBoolean("amoled_black", prefsObj.amoledBlack)
            .apply()
        _state.update { it.copy(themePrefs = prefsObj) }
    }

    fun commitUndoBatch() {
        val base = pendingUndoBaseline ?: return
        pendingUndoBaseline = null
        if (undoStack.size >= 150) undoStack.removeFirst()
        undoStack.addLast(base)
        redoStack.clear()
        _state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = false) }
        _state.value.activeProject?.let { persistProjectDebounced(it); updateLosslessReportDebounced(it) }
    }

    fun undo() {
        val curr = _state.value.activeProject ?: return
        pendingUndoBaseline = null
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(curr)
        val validSelection = _state.value.selectedClipId?.takeIf { sel -> prev.tracks.any { t -> t.clips.any { it.id == sel } } }
        _state.update { it.copy(activeProject = prev, selectedClipId = validSelection, canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
        persistProjectDebounced(prev)
        updateLosslessReportDebounced(prev)
        clampPlayhead()
    }

    fun redo() {
        val curr = _state.value.activeProject ?: return
        pendingUndoBaseline = null
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(curr)
        val validSelection = _state.value.selectedClipId?.takeIf { sel -> next.tracks.any { t -> t.clips.any { it.id == sel } } }
        _state.update { it.copy(activeProject = next, selectedClipId = validSelection, canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
        persistProjectDebounced(next)
        updateLosslessReportDebounced(next)
        clampPlayhead()
    }

    fun openSheet(sheet: ActiveSheet) {
        val clipRequired = sheet in setOf(
            ActiveSheet.Speed, ActiveSheet.Adjust, ActiveSheet.Filters, ActiveSheet.Effects,
            ActiveSheet.Transition, ActiveSheet.Mask, ActiveSheet.Chroma, ActiveSheet.Keyframe,
            ActiveSheet.Transform, ActiveSheet.Animation, ActiveSheet.AiTools,
        )
        if (clipRequired && _state.value.selectedClip == null) {
            val proj = _state.value.activeProject
            val fallback = proj?.tracks?.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips
                ?.firstOrNull { _state.value.playheadUs in it.timelineStartUs..it.timelineEndUs }
                ?: proj?.tracks?.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips?.firstOrNull()
            if (fallback == null) {
                _state.update { it.copy(message = "Import a video clip first") }
                return
            }
            _state.update { it.copy(selectedClipId = fallback.id, activeSheet = sheet) }
            return
        }
        _state.update { it.copy(activeSheet = sheet) }
    }

    fun dismissSheet() { commitUndoBatch(); _state.update { it.copy(activeSheet = ActiveSheet.None) } }
    fun clearMessage() = _state.update { it.copy(message = null) }
    fun clearExportState() = _state.update { it.copy(exportState = ExportUiState()) }

    fun runExport(options: ExportOptions) {
        val proj = _state.value.activeProject ?: return
        if (_state.value.exportState.running) return
        pausePlayback()
        _state.update { it.copy(exportState = ExportUiState(running = true, progress = 0.05f, status = "Analyzing cuts")) }
        viewModelScope.launch {
            runCatching {
                ExportEngine.exportProject(getApplication(), proj, options) { p, label ->
                    _state.update { it.copy(exportState = it.exportState.copy(running = true, progress = p, status = label)) }
                }
            }.onSuccess { result ->
                _state.update { it.copy(exportState = ExportUiState(running = false, progress = 1f, status = "Saved", result = result)) }
            }.onFailure { err ->
                _state.update { it.copy(exportState = ExportUiState(running = false, progress = 0f, error = err.message ?: "Export failed")) }
            }
        }
    }

    private fun clampPlayhead() {
        val total = _state.value.activeProject?.totalDurationUs ?: 0L
        if (_state.value.playheadUs > total) _state.update { it.copy(playheadUs = total) }
    }

    private fun mutateClip(clipId: String, repack: Boolean = false, transform: (Clip) -> Clip) {
        mutateProject { p ->
            val updated = p.tracks.map { t -> t.copy(clips = t.clips.map { c -> if (c.id == clipId) transform(c) else c }) }
            val next = p.copy(tracks = updated)
            if (repack) repackMain(next) else next
        }
    }

    private fun mutateClipPreview(clipId: String, repack: Boolean = false, transform: (Clip) -> Clip) {
        val curr = _state.value.activeProject ?: return
        if (pendingUndoBaseline == null) pendingUndoBaseline = curr
        val updated = curr.tracks.map { t -> t.copy(clips = t.clips.map { c -> if (c.id == clipId) transform(c) else c }) }
        val next = (if (repack) repackMain(curr.copy(tracks = updated)) else curr.copy(tracks = updated)).copy(updatedAtMs = System.currentTimeMillis())
        _state.update { it.copy(activeProject = next) }
        persistProjectDebounced(next)
        updateLosslessReportDebounced(next)
    }

    private fun mutateClipQuiet(clipId: String, transform: (Clip) -> Clip) {
        val curr = _state.value.activeProject ?: return
        val next = curr.copy(tracks = curr.tracks.map { t -> t.copy(clips = t.clips.map { c -> if (c.id == clipId) transform(c) else c }) })
        _state.update { it.copy(activeProject = next) }
        persistProjectDebounced(next)
    }

    private fun mutateProject(transform: (Project) -> Project) {
        val curr = _state.value.activeProject ?: return
        pendingUndoBaseline = null
        if (undoStack.size >= 150) undoStack.removeFirst()
        undoStack.addLast(curr)
        redoStack.clear()
        val next = transform(curr).copy(updatedAtMs = System.currentTimeMillis())
        _state.update { it.copy(activeProject = next, canUndo = undoStack.isNotEmpty(), canRedo = false) }
        persistProjectDebounced(next)
        updateLosslessReportDebounced(next)
    }

    private fun repackMain(p: Project): Project = p.copy(
        tracks = p.tracks.map { t ->
            if (t.kind != TrackKind.MAIN_VIDEO) t else {
                var cursor = 0L
                val repacked = t.clips.map { c ->
                    val out = c.copy(timelineStartUs = cursor)
                    cursor += out.durationUs
                    out
                }
                t.copy(clips = repacked)
            }
        },
    )

    private fun persistProjectDebounced(p: Project) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) { delay(350); saveProjectNow(p) }
    }

    private fun saveProjectNow(p: Project) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        if (NativeCore.isLoaded) NativeCore.saveProject(dir, NativeCore.json.encodeToString(p))
    }

    private fun updateLosslessReportDebounced(p: Project) {
        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch(Dispatchers.Default) {
            delay(180)
            val report = NativeCore.safeAnalyzeLossless(p)
            _state.update { it.copy(losslessReport = report) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (_state.value.isRecordingVoiceover) voiceoverRecorder.stop()
        AiCutoutEngine.release()
    }
}
