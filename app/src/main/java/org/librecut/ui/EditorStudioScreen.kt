package org.librecut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.librecut.R
import org.librecut.nativecore.AspectRatio
import org.librecut.nativecore.ExportStrategy
import org.librecut.nativecore.TimecodeFormatter
import org.librecut.nativecore.TrackKind
import org.librecut.ui.components.TimelineCanvas
import org.librecut.ui.components.ToolDock
import org.librecut.ui.components.ToolDockFactory
import org.librecut.ui.theme.LocalStudioColors
import org.librecut.ui.theme.TabularMonoStyle

@Composable
fun EditorStudioScreen(
    ui: EditorUiState,
    onBack: () -> Unit,
    onAddVideo: () -> Unit,
    onAddOverlay: () -> Unit,
    onAddAudio: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectClip: (String?) -> Unit,
    onSplit: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onKeyframe: () -> Unit,
    onReverse: () -> Unit,
    onFreeze: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onToggleMute: (String) -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    onTransformDelta: (Float, Float, Float, Float) -> Unit,
) {
    val project = ui.activeProject ?: return
    val studio = LocalStudioColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // Top Studio Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = "Back", modifier = Modifier.size(20.dp))
                }
                Column {
                    Text(
                        text = project.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Signature lossless eligibility badge
                    val badgeText = TimecodeFormatter.formatStrategyBadge(ui.losslessReport)
                    val badgeColor = when (ui.losslessReport.strategy) {
                        ExportStrategy.PURE_LOSSLESS -> studio.lossless
                        ExportStrategy.SMART_CUT -> studio.playhead
                        ExportStrategy.FULL_GPU_RENDER -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(badgeColor),
                        )
                        Text(
                            text = badgeText,
                            style = TabularMonoStyle.copy(color = badgeColor),
                        )
                        Text(
                            text = project.aspectRatio.label,
                            style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { onOpenSheet(ActiveSheet.Settings) }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_settings),
                        contentDescription = "Diagnostics",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Button(
                    onClick = { onOpenSheet(ActiveSheet.Export) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.height(40.dp).padding(end = 4.dp),
                ) {
                    Text("Export", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        if (ui.isBusy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
        } else {
            HorizontalDivider(color = studio.hairline)
        }

        // Video Monitor Stage — the single bright element carrying the content color
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF09090B))
                .padding(horizontal = 20.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            val canvasRatio = when (project.aspectRatio) {
                AspectRatio.PORTRAIT_9_16 -> 9f / 16f
                AspectRatio.LANDSCAPE_16_9 -> 16f / 9f
                AspectRatio.SQUARE_1_1 -> 1f
                AspectRatio.PORTRAIT_4_5 -> 4f / 5f
                AspectRatio.CLASSIC_4_3 -> 4f / 3f
                AspectRatio.CINEMA_21_9 -> 21f / 9f
            }
            val activeClip = project.tracks
                .firstOrNull { it.kind == TrackKind.MAIN_VIDEO }
                ?.clips
                ?.firstOrNull { ui.playheadUs in it.timelineStartUs until it.timelineEndUs }
            val activeText = project.tracks
                .firstOrNull { it.kind == TrackKind.TEXT }
                ?.clips
                ?.firstOrNull { ui.playheadUs in it.timelineStartUs until it.timelineEndUs }

            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(canvasRatio, matchHeightConstraintsFirst = true)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF141418))
                    .border(
                        width = if (ui.selectedClipId != null) 1.dp else 1.dp,
                        color = if (ui.selectedClipId != null) studio.playhead.copy(alpha = 0.7f) else studio.hairline,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .pointerInput(ui.selectedClipId) {
                        detectTransformGestures { _, pan, zoom, rotation ->
                            if (ui.selectedClipId != null) {
                                onTransformDelta(pan.x / size.width.coerceAtLeast(1), pan.y / size.height.coerceAtLeast(1), zoom, rotation)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (activeClip == null && project.tracks.firstOrNull()?.clips.isNullOrEmpty()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.clickable(onClick = onAddVideo).padding(16.dp),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_add),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                        Text("Import media", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                } else if (activeClip != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = activeClip.sourceName.ifBlank { "Clip" },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${activeClip.colorGrading.lutId ?: "Original"} · %.2fx".format(activeClip.speed.constantRate),
                            style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                        )
                    }
                }

                if (activeText?.text != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp, start = 12.dp, end = 12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB80D0D0F))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(activeText.text.text, style = MaterialTheme.typography.titleSmall, color = Color.White)
                    }
                }
            }
        }

        // Transport bar
        HorizontalDivider(color = studio.hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Left: Play/Pause + Tabular Timecode
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painter = painterResource(if (ui.isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = if (ui.isPlaying) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Text(
                    text = TimecodeFormatter.formatTabular(ui.playheadUs),
                    style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                )
                Text(
                    text = "/ ${TimecodeFormatter.formatTabular(project.totalDurationUs)}",
                    style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                )
            }

            // Right: Keyframe, Undo, Redo
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onKeyframe,
                    enabled = ui.selectedClipId != null,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_keyframe),
                        contentDescription = "Add keyframe",
                        tint = if (ui.selectedClipId != null) studio.playhead else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onUndo, enabled = ui.canUndo, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_undo),
                        contentDescription = "Undo",
                        tint = if (ui.canUndo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onRedo, enabled = ui.canRedo, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_redo),
                        contentDescription = "Redo",
                        tint = if (ui.canRedo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        HorizontalDivider(color = studio.hairline)

        // Multi-track timeline
        TimelineCanvas(
            project = project,
            selectedClipId = ui.selectedClipId,
            eligibleLosslessIds = ui.losslessReport.eligibleClipIds.toSet(),
            waveforms = ui.waveforms,
            playheadUs = ui.playheadUs,
            zoomPxPerSec = ui.timelineZoomPxPerSec,
            onSeek = onSeek,
            onSelectClip = onSelectClip,
            onZoomChange = onZoomChange,
            onToggleMute = onToggleMute,
            onOpenTransition = { onOpenSheet(ActiveSheet.Transition) },
            modifier = Modifier.height(236.dp),
        )
        HorizontalDivider(color = studio.hairline)

        // Contextual CapCut bottom tool dock
        val actions = if (ui.selectedClipId == null) {
            ToolDockFactory.rootActions(
                onAddMedia = onAddVideo,
                onSplit = onSplit,
                onAudio = { onOpenSheet(ActiveSheet.Audio) },
                onText = { onOpenSheet(ActiveSheet.Text) },
                onSticker = { onOpenSheet(ActiveSheet.Sticker) },
                onOverlay = onAddOverlay,
                onEffects = { onOpenSheet(ActiveSheet.Effects) },
                onFilters = { onOpenSheet(ActiveSheet.Filters) },
                onAdjust = { onOpenSheet(ActiveSheet.Adjust) },
                onCanvas = { onOpenSheet(ActiveSheet.Canvas) },
            )
        } else {
            ToolDockFactory.clipActions(
                onSplit = onSplit,
                onSpeed = { onOpenSheet(ActiveSheet.Speed) },
                onVolume = { onOpenSheet(ActiveSheet.Audio) },
                onAdjust = { onOpenSheet(ActiveSheet.Adjust) },
                onFilters = { onOpenSheet(ActiveSheet.Filters) },
                onEffects = { onOpenSheet(ActiveSheet.Effects) },
                onTransition = { onOpenSheet(ActiveSheet.Transition) },
                onMask = { onOpenSheet(ActiveSheet.Mask) },
                onChroma = { onOpenSheet(ActiveSheet.Chroma) },
                onKeyframe = onKeyframe,
                onReverse = onReverse,
                onFreeze = onFreeze,
                onDuplicate = onDuplicate,
                onDelete = onDelete,
                onBack = { onSelectClip(null) },
            )
        }
        ToolDock(actions = actions)
    }
}
