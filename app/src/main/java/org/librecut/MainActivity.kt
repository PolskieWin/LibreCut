package org.librecut

import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
            LibreCutTheme(darkTheme = true, dynamicColor = false) {
                val ui by viewModel.state.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) viewModel.importVideoUri(uri, asOverlay = false)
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
                            projects = ui.projects,
                            backendLabel = ui.gpuReport.selectedBackend.uppercase(),
                            onNewProject = { viewModel.createProject() },
                            onLosslessQuickCut = {
                                viewModel.createProject(quickLossless = true)
                                videoPicker.launch(arrayOf("video/*"))
                            },
                            onOpenProject = { viewModel.openProject(it) },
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
                            onSplit = { viewModel.splitAtPlayhead() },
                            onUndo = { viewModel.undo() },
                            onRedo = { viewModel.redo() },
                            onKeyframe = { viewModel.addKeyframeAtPlayhead() },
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
                        onImportSrt = { viewModel.importSrtText(it) },
                        onAddSticker = { id, label -> viewModel.addStickerClip(id, label) },
                        onUpdateAudio = { viewModel.updateAudio(it) },
                        onImportAudio = { audioPicker.launch(arrayOf("audio/*")) },
                        onUpdateAspect = { viewModel.updateAspectRatio(it) },
                        onUpdateBackground = { viewModel.updateBackground(it) },
                        onUpdateFps = { viewModel.updateFps(it) },
                        onStartExport = { viewModel.runExport(it) },
                        onClearExport = { viewModel.clearExportState() },
                    )

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp),
                    )
                }
            }
        }
    }
}
