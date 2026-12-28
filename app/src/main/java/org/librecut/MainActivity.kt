package org.librecut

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

                // Pause playback whenever the app enters background.
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_STOP) {
                            viewModel.pausePlayback()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                // Back returns from Editor -> ProjectsHub instead of closing the app.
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
                            backendLabel = "GLES 3.0",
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
                            onAddAudio = { audioPicker.launch(arrayOf("audio/*")) },
                            onTogglePlay = { viewModel.togglePlayback() },
                            onSeek = { viewModel.seekTo(it) },
                            onZoomChange = { viewModel.setZoom(it) },
                            onSelectClip = { viewModel.selectClip(it) },
                            onTrimClip = { id, inUs, outUs -> viewModel.trimClip(id, inUs, outUs) },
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
                            onTransformDelta = { dx, dy, zoom, rot ->
                                val curr = ui.selectedClip?.transform ?: return@EditorStudioScreen
                                viewModel.updateTransform(
                                    curr.copy(
                                        x = (curr.x + dx * 2f).coerceIn(-2f, 2f),
                                        y = (curr.y + dy * 2f).coerceIn(-2f, 2f),
                                        scale = (curr.scale * zoom).coerceIn(0.2f, 4f),
                                        rotationDeg = curr.rotationDeg + rot,
                                    ),
                                )
                            },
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
                        onAddText = { viewModel.addTextClip(it) },
                        onUpdateText = { id, cfg -> viewModel.updateTextClip(id, cfg) },
                        onImportSrt = { viewModel.importSrtText(it) },
                        onAddSticker = { id, label -> viewModel.addStickerClip(id, label) },
                        onUpdateAudio = { viewModel.updateAudio(it) },
                        onExtractAudio = { viewModel.extractAudioFromSelected() },
                        onImportAudio = { audioPicker.launch(arrayOf("audio/*")) },
                        onAddKeyframe = { viewModel.addKeyframeAtPlayhead(it) },
                        onDeleteKeyframe = { clipId, kfId -> viewModel.deleteKeyframe(clipId, kfId) },
                        onUpdateAspect = { viewModel.updateAspectRatio(it) },
                        onUpdateBackground = { viewModel.updateBackground(it) },
                        onUpdateFps = { viewModel.updateFps(it) },
                        onUpdateTheme = { viewModel.updateThemePrefs(it) },
                        onStartExport = { viewModel.runExport(it) },
                        onClearExport = { viewModel.clearExportState() },
                    )

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp),
                    )
                }
            }
        }
    }
}
