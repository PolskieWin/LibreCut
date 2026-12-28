package org.librecut

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.librecut.ui.ActiveSheet
import org.librecut.ui.EditorStudioScreen
import org.librecut.ui.EditorViewModel
import org.librecut.ui.ProjectsHubScreen
import org.librecut.ui.sheets.StudioSheetHost
import org.librecut.ui.theme.LibreCutTheme

class MainActivity : ComponentActivity() {
    private val viewModel: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val ui by viewModel.state.collectAsState()
            LibreCutTheme(
                darkTheme = ui.themePrefs.darkTheme,
                dynamicColor = ui.themePrefs.dynamicColor,
                amoledBlack = ui.themePrefs.amoledBlack,
            ) {
                val snackbarHostState = remember { SnackbarHostState() }
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_STOP) viewModel.pausePlayback()
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                BackHandler(enabled = ui.activeProject != null && ui.activeSheet == ActiveSheet.None) {
                    viewModel.closeEditor()
                }

                val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) viewModel.importVideoUri(uri, asOverlay = false)
                }
                val quickCutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) viewModel.startQuickCutWithUri(uri)
                }
                val overlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) viewModel.importVideoUri(uri, asOverlay = true)
                }
                val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) viewModel.importAudioUri(uri)
                }
                val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    if (granted) viewModel.startVoiceover()
                }

                LaunchedEffect(ui.message) {
                    val msg = ui.message
                    if (msg != null) {
                        snackbarHostState.showSnackbar(msg)
                        viewModel.clearMessage()
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    if (ui.activeProject == null) {
                        ProjectsHubScreen(
                            isLoading = ui.isLoadingProjects,
                            projects = ui.projects,
                            projectThumbs = ui.projectThumbs,
                            nativeLoaded = ui.nativeLoaded,
                            onNewProject = { viewModel.createProject() },
                            onLosslessQuickCut = { quickCutPicker.launch(arrayOf("video/*")) },
                            onOpenProject = { viewModel.openProject(it) },
                            onRenameProject = { id, name -> viewModel.renameProject(id, name) },
                            onDeleteProject = { viewModel.deleteProject(it) },
                            onOpenSettings = { viewModel.openSheet(ActiveSheet.Settings) },
                        )
                    } else {
                        EditorStudioScreen(
                            ui = ui,
                            onBack = { viewModel.closeEditor() },
                            onAddVideo = { videoPicker.launch(arrayOf("video/*")) },
                            onAddOverlay = { overlayPicker.launch(arrayOf("video/*")) },
                            onTogglePlay = { viewModel.togglePlayback() },
                            onSeek = { viewModel.seekTo(it) },
                            onZoomChange = { viewModel.setZoom(it) },
                            onSelectClip = { viewModel.selectClip(it) },
                            onTrimDelta = { id, lp, rp, pps -> viewModel.trimClipByDelta(id, lp, rp, pps) },
                            onTrimFinished = { viewModel.commitUndoBatch() },
                            onSplit = { viewModel.splitAtPlayhead() },
                            onUndo = { viewModel.undo() },
                            onRedo = { viewModel.redo() },
                            onKeyframe = { viewModel.openSheet(ActiveSheet.Keyframe) },
                            onReverse = { viewModel.toggleReverseSelected() },
                            onFreeze = { viewModel.insertFreezeFrame() },
                            onDuplicate = { viewModel.duplicateSelectedClip() },
                            onDelete = { viewModel.deleteSelectedClip() },
                            onToggleMute = { viewModel.toggleTrackMute(it) },
                            onOpenSheet = { viewModel.openSheet(it) },
                            onTransformDelta = { dx, dy, zoom, rot -> viewModel.applyTransformDelta(dx, dy, zoom, rot) },
                            onTransformEnd = { viewModel.commitUndoBatch() },
                        )
                    }

                    StudioSheetHost(
                        ui = ui,
                        onDismiss = { viewModel.dismissSheet() },
                        onUpdateSpeed = { viewModel.updateSpeed(it) },
                        onUpdateGrading = { viewModel.updateColorGrading(it) },
                        onUpdateEffect = { viewModel.updateEffect(it) },
                        onUpdateTransition = { viewModel.updateTransition(it) },
                        onUpdateMask = { viewModel.updateMask(it) },
                        onUpdateChroma = { viewModel.updateChromaKey(it) },
                        onUpdateTransform = { viewModel.updateTransform(it) },
                        onRotate90 = { viewModel.rotateSelected90() },
                        onFlipH = { viewModel.flipSelectedH() },
                        onFlipV = { viewModel.flipSelectedV() },
                        onUpdateAnimation = { viewModel.updateAnimation(it) },
                        onDownloadModel = { viewModel.downloadAiModel(it) },
                        onDeleteModel = { viewModel.deleteAiModel(it) },
                        onRunAutoCaptions = { viewModel.runAutoCaptions(it) },
                        onToggleAiCutout = { viewModel.toggleAiCutout() },
                        onRunAutoBeatCut = { viewModel.runAutoBeatCut() },
                        onRunAutoEnhance = { viewModel.runAutoEnhance() },
                        onAddText = { viewModel.addTextClip(it) },
                        onUpdateText = { id, cfg -> viewModel.updateTextClip(id, cfg) },
                        onImportSrt = { viewModel.importSrtText(it) },
                        onAddSticker = { id, label -> viewModel.addStickerClip(id, label) },
                        onUpdateAudio = { viewModel.updateAudio(it) },
                        onExtractAudio = { viewModel.extractAudioFromSelected() },
                        onImportAudio = { audioPicker.launch(arrayOf("audio/*")) },
                        onToggleVoiceover = {
                            if (ui.isRecordingVoiceover) {
                                viewModel.stopVoiceover()
                            } else if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                viewModel.startVoiceover()
                            } else {
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onAddKeyframe = { viewModel.addKeyframeAtPlayhead(it) },
                        onDeleteKeyframe = { clipId, kfId -> viewModel.deleteKeyframe(clipId, kfId) },
                        onUpdateAspect = { viewModel.updateAspectRatio(it) },
                        onUpdateBackground = { viewModel.updateBackground(it) },
                        onUpdateFps = { viewModel.updateFps(it) },
                        onUpdateTheme = { viewModel.updateThemePrefs(it) },
                        onStartExport = { viewModel.runExport(it) },
                        onClearExport = { viewModel.clearExportState() },
                    )

                    SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp))
                }
            }
        }
    }
}
