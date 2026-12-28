package org.librecut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.librecut.R
import org.librecut.media.VideoPreviewSurface
import org.librecut.nativecore.AspectRatio
import org.librecut.nativecore.ExportStrategy
import org.librecut.nativecore.TimecodeFormatter
import org.librecut.nativecore.TrackKind
import org.librecut.ui.components.TimelineCanvas
import org.librecut.ui.components.ToolDock
import org.librecut.ui.components.ToolDockFactory
import org.librecut.ui.theme.DigitRoll
import org.librecut.ui.theme.LocalStudioColors
import org.librecut.ui.theme.StudioHaptic
import org.librecut.ui.theme.TabularMonoStyle
import org.librecut.ui.theme.rememberHaptics
import org.librecut.ui.theme.statePulse

@Composable
fun EditorStudioScreen(
    ui: EditorUiState,
    onBack: () -> Unit,
    onAddVideo: () -> Unit,
    onAddOverlay: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectClip: (String?) -> Unit,
    onTrimDelta: (String, Float, Float, Float) -> Unit,
    onTrimFinished: () -> Unit,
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
    onTransformEnd: () -> Unit,
) {
    val project = ui.activeProject ?: return
    val studio = LocalStudioColors.current
    val haptic = rememberHaptics()
    val latestTransform by rememberUpdatedState(onTransformDelta)
    val latestTransformEnd by rememberUpdatedState(onTransformEnd)

    val mainTrack = project.tracks.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }
    val overlayTrack = project.tracks.firstOrNull { it.kind == TrackKind.OVERLAY && !it.muted }
    val audioTrack = project.tracks.firstOrNull { it.kind == TrackKind.AUDIO }
    val activeClip = mainTrack?.clips?.firstOrNull { ui.playheadUs in it.timelineStartUs until it.timelineEndUs }
        ?: mainTrack?.clips?.lastOrNull()
    val activeOverlay = overlayTrack?.clips?.firstOrNull { ui.playheadUs in it.timelineStartUs until it.timelineEndUs }
    val activeAudioClip = audioTrack?.clips?.firstOrNull { ui.playheadUs in it.timelineStartUs until it.timelineEndUs }
    val activeTexts = project.tracks.firstOrNull { it.kind == TrackKind.TEXT && !it.muted }?.clips
        ?.filter { ui.playheadUs in it.timelineStartUs..it.timelineEndUs }.orEmpty()
    val activeStickers = project.tracks.firstOrNull { it.kind == TrackKind.STICKER && !it.muted }?.clips
        ?.filter { ui.playheadUs in it.timelineStartUs..it.timelineEndUs }.orEmpty()

    val monitorBlock: @Composable (Modifier) -> Unit = { mod ->
        BoxWithConstraints(
            modifier = mod
                .background(studio.monitorSurface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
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
            val availW = maxWidth
            val availH = maxHeight
            val boxW = if (availW / availH > canvasRatio) availH * canvasRatio else availW
            val boxH = if (availW / availH > canvasRatio) availH else availW / canvasRatio

            Box(
                modifier = Modifier
                    .size(width = boxW.coerceAtLeast(80.dp), height = boxH.coerceAtLeast(80.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
                    .border(1.dp, if (ui.selectedClipId != null) studio.playhead.copy(alpha = 0.7f) else studio.hairline, RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, rotation ->
                            latestTransform(pan.x / size.width.coerceAtLeast(1), pan.y / size.height.coerceAtLeast(1), zoom, rotation)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (activeClip != null && activeClip.sourcePath.isNotBlank()) {
                    VideoPreviewSurface(
                        videoClip = activeClip,
                        overlayClip = activeOverlay,
                        extraAudioClip = activeAudioClip,
                        cutoutMatte = ui.aiState.cutoutMatte,
                        background = project.background,
                        playheadUs = ui.playheadUs,
                        isPlaying = ui.isPlaying,
                        videoTrackMuted = mainTrack?.muted == true,
                        audioTrackMuted = audioTrack?.muted == true,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    FilledTonalButton(
                        onClick = { haptic(StudioHaptic.Tap); onAddVideo() },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import video")
                    }
                }

                // Live sticker badges
                Column(
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    activeStickers.forEach { stk ->
                        stk.sticker?.let { s ->
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
                                Text(s.label, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSecondaryContainer), modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                        }
                    }
                }

                // Live styled text & Whisper auto-captions
                Column(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp, start = 12.dp, end = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    activeTexts.forEach { txtClip ->
                        txtClip.text?.let { cfg ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(cfg.backgroundArgb.toInt()))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = cfg.text,
                                    color = Color(cfg.colorArgb.toInt()),
                                    fontSize = (cfg.sizeSp * 0.65f).coerceIn(12f, 28f).sp,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val transportAndTimeline: @Composable (Modifier, Boolean) -> Unit = { mod, isLandscape ->
        Column(modifier = mod.background(MaterialTheme.colorScheme.surface)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledIconToggleButton(
                        checked = ui.isPlaying,
                        onCheckedChange = {
                            haptic(if (ui.isPlaying) StudioHaptic.Stop else StudioHaptic.Start)
                            onTogglePlay()
                        },
                        shape = if (ui.isPlaying) RoundedCornerShape(14.dp) else CircleShape,
                        colors = IconButtonDefaults.filledIconToggleButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            checkedContainerColor = studio.playhead,
                            checkedContentColor = studio.onPlayhead,
                        ),
                        modifier = Modifier.size(48.dp).statePulse(ui.isPlaying),
                    ) {
                        Icon(painter = painterResource(if (ui.isPlaying) R.drawable.ic_pause else R.drawable.ic_play), contentDescription = if (ui.isPlaying) "Pause" else "Play", modifier = Modifier.size(20.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ui.isPlaying) {
                            // Calm static tabular clock during 60Hz playback (zero spring churn)
                            Text(TimecodeFormatter.formatTabular(ui.playheadUs), style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurface))
                        } else {
                            DigitRoll(text = TimecodeFormatter.formatTabular(ui.playheadUs), style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurface))
                        }
                        Text(" / ${TimecodeFormatter.formatTabular(project.totalDurationUs)}", style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onKeyframe, enabled = ui.selectedClipId != null, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_keyframe), contentDescription = "Keyframes", tint = if (ui.selectedClipId != null) studio.playhead else MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onUndo, enabled = ui.canUndo, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_undo), contentDescription = "Undo", tint = if (ui.canUndo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onRedo, enabled = ui.canRedo, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_redo), contentDescription = "Redo", tint = if (ui.canRedo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                    }
                }
            }

            TimelineCanvas(
                project = project,
                selectedClipId = ui.selectedClipId,
                eligibleLosslessIds = ui.losslessReport.eligibleClipIds.toSet(),
                waveforms = ui.waveforms,
                playheadUs = ui.playheadUs,
                isPlaying = ui.isPlaying,
                zoomPxPerSec = ui.timelineZoomPxPerSec,
                onSeek = onSeek,
                onSelectClip = onSelectClip,
                onTrimDelta = onTrimDelta,
                onTrimFinished = onTrimFinished,
                onZoomChange = onZoomChange,
                onToggleMute = onToggleMute,
                onOpenTransition = { onOpenSheet(ActiveSheet.Transition) },
                modifier = if (isLandscape) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(252.dp),
            )
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = "Back", modifier = Modifier.size(20.dp))
                }
                Column {
                    Text(project.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val badgeText = TimecodeFormatter.formatStrategyBadge(ui.losslessReport)
                    val badgeColor = when (ui.losslessReport.strategy) {
                        ExportStrategy.PURE_LOSSLESS -> studio.lossless
                        ExportStrategy.SMART_CUT -> studio.playhead
                        ExportStrategy.FULL_GPU_RENDER -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(badgeColor))
                        Text(badgeText, style = TabularMonoStyle.copy(color = badgeColor))
                        Text(project.aspectRatio.label, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { onOpenSheet(ActiveSheet.Settings) }, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                Button(
                    onClick = { haptic(StudioHaptic.Tap); latestTransformEnd(); onOpenSheet(ActiveSheet.Export) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.height(48.dp).padding(end = 4.dp),
                ) { Text("Export", style = MaterialTheme.typography.labelLargeEmphasized) }
            }
        }

        if (ui.isBusy || ui.aiState.captionRunning) {
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val isLandscape = maxWidth > maxHeight && maxHeight < 560.dp
            if (isLandscape) {
                Row(modifier = Modifier.fillMaxSize()) {
                    monitorBlock(Modifier.weight(1f).fillMaxHeight())
                    transportAndTimeline(Modifier.weight(1.1f).fillMaxHeight(), true)
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    monitorBlock(Modifier.fillMaxWidth().weight(1f))
                    transportAndTimeline(Modifier.fillMaxWidth(), false)
                }
            }
        }

        val actions = if (ui.selectedClipId == null) {
            ToolDockFactory.rootActions(
                onAddMedia = onAddVideo,
                onSplit = onSplit,
                onAudio = { onOpenSheet(ActiveSheet.Audio) },
                onText = { onOpenSheet(ActiveSheet.Text) },
                onAiTools = { onOpenSheet(ActiveSheet.AiTools) },
                onSticker = { onOpenSheet(ActiveSheet.Sticker) },
                onOverlay = onAddOverlay,
                onEffects = { onOpenSheet(ActiveSheet.Effects) },
                onFilters = { onOpenSheet(ActiveSheet.Filters) },
                onAdjust = { onOpenSheet(ActiveSheet.Adjust) },
                onCanvas = { onOpenSheet(ActiveSheet.Canvas) },
            )
        } else {
            ToolDockFactory.clipActions(
                clip = ui.selectedClip,
                onSplit = onSplit,
                onSpeed = { onOpenSheet(ActiveSheet.Speed) },
                onVolume = { onOpenSheet(ActiveSheet.Audio) },
                onAiTools = { onOpenSheet(ActiveSheet.AiTools) },
                onAnimation = { onOpenSheet(ActiveSheet.Animation) },
                onTransform = { onOpenSheet(ActiveSheet.Transform) },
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
