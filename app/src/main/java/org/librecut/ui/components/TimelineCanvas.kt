package org.librecut.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.librecut.R
import org.librecut.media.ThumbnailExtractor
import org.librecut.nativecore.Clip
import org.librecut.nativecore.Project
import org.librecut.nativecore.TimecodeFormatter
import org.librecut.nativecore.TrackKind
import org.librecut.nativecore.TransitionType
import org.librecut.ui.theme.LocalStudioColors
import org.librecut.ui.theme.StudioHaptic
import org.librecut.ui.theme.TabularMonoStyle
import org.librecut.ui.theme.rememberHaptics
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Multi-track CapCut timeline with:
 * - Real video filmstrip thumbnails inside video/overlay clips
 * - Draggable left/right trim handles on the selected clip
 * - Drag-to-scrub playhead + automatic horizontal scroll follow during playback
 * - Vertical scroll so all 5 tracks fit cleanly without clipping Audio
 * - >= 48dp touch targets on track mute headers & transition chips
 */
@Composable
fun TimelineCanvas(
    project: Project,
    selectedClipId: String?,
    eligibleLosslessIds: Set<String>,
    waveforms: Map<String, List<Float>>,
    playheadUs: Long,
    isPlaying: Boolean,
    zoomPxPerSec: Float,
    onSeek: (Long) -> Unit,
    onSelectClip: (String?) -> Unit,
    onTrimClip: (String, Long, Long) -> Unit,
    onTrimFinished: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onToggleMute: (String) -> Unit,
    onOpenTransition: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    val density = LocalDensity.current
    val haptic = rememberHaptics()
    val totalDurSec = max(10f, (project.totalDurationUs / 1_000_000f) + 4f)
    val contentWidthDp = with(density) { (totalDurSec * zoomPxPerSec).toDp() }
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    val leadPadDp = 16.dp
    val leadPx = with(density) { leadPadDp.toPx() }

    // Keep playhead in view during playback.
    LaunchedEffect(playheadUs, isPlaying) {
        if (isPlaying) {
            val phX = (leadPx + (playheadUs / 1_000_000f) * zoomPxPerSec).roundToInt()
            val target = (phX - 240).coerceAtLeast(0)
            if (phX < hScroll.value || phX > hScroll.value + 520) {
                hScroll.scrollTo(target)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .pointerInput(zoomPxPerSec) {
                detectTransformGestures { _, _, zoom, _ ->
                    if (zoom != 1f) onZoomChange(zoomPxPerSec * zoom)
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(vScroll),
        ) {
            // Fixed left track mute column (>=48dp wide)
            Column(
                modifier = Modifier
                    .width(48.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(top = 24.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                project.tracks.forEach { track ->
                    val iconRes = when (track.kind) {
                        TrackKind.MAIN_VIDEO -> R.drawable.ic_layers
                        TrackKind.OVERLAY -> R.drawable.ic_layers
                        TrackKind.TEXT -> R.drawable.ic_text
                        TrackKind.STICKER -> R.drawable.ic_effects
                        TrackKind.AUDIO -> if (track.muted) R.drawable.ic_mute else R.drawable.ic_audio
                    }
                    val trackH = if (track.kind == TrackKind.MAIN_VIDEO) 58.dp else 48.dp
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(trackH)
                            .clickable {
                                haptic(StudioHaptic.Tap)
                                onToggleMute(track.id)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = "${track.name} mute toggle",
                            tint = if (track.muted) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Scrollable multi-track lanes + scrubbable ruler
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(hScroll)
                    .padding(bottom = 8.dp)
                    .pointerInput(zoomPxPerSec) {
                        detectTapGestures { pos ->
                            val sec = ((pos.x - leadPx).coerceAtLeast(0f)) / zoomPxPerSec
                            onSeek((sec * 1_000_000f).toLong())
                            onSelectClip(null)
                        }
                    },
            ) {
                Column(
                    modifier = Modifier
                        .width(contentWidthDp + leadPadDp * 2)
                        .padding(start = leadPadDp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Scrubbable timecode ruler
                    TimeRuler(
                        totalSec = totalDurSec.toInt(),
                        pxPerSec = zoomPxPerSec,
                        onScrubToX = { xPx ->
                            val sec = (xPx / zoomPxPerSec).coerceAtLeast(0f)
                            onSeek((sec * 1_000_000f).toLong())
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp),
                    )

                    project.tracks.forEach { track ->
                        val laneHeight = if (track.kind == TrackKind.MAIN_VIDEO) 58.dp else 48.dp
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(laneHeight)
                                .background(
                                    if (track.kind == TrackKind.MAIN_VIDEO) {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    } else {
                                        Color.Transparent
                                    },
                                    RoundedCornerShape(8.dp),
                                ),
                        ) {
                            track.clips.forEach { clip ->
                                val startPx = (clip.timelineStartUs / 1_000_000f) * zoomPxPerSec
                                val rawWidthPx = (clip.durationUs / 1_000_000f) * zoomPxPerSec
                                val widthPx = max(24f, rawWidthPx)
                                val widthDp = with(density) { widthPx.toDp() }
                                val isSelected = clip.id == selectedClipId
                                val isLossless = track.kind == TrackKind.MAIN_VIDEO && eligibleLosslessIds.contains(clip.id)

                                ClipBlock(
                                    clip = clip,
                                    kind = track.kind,
                                    selected = isSelected,
                                    isLossless = isLossless,
                                    waveform = waveforms[clip.id].orEmpty(),
                                    pxPerSec = zoomPxPerSec,
                                    onClick = {
                                        haptic(StudioHaptic.Tap)
                                        onSelectClip(clip.id)
                                    },
                                    onTrimLeft = { deltaPx ->
                                        val deltaUs = ((deltaPx / zoomPxPerSec) * 1_000_000f * clip.speed.constantRate).toLong()
                                        onTrimClip(clip.id, clip.sourceInUs + deltaUs, clip.sourceOutUs)
                                    },
                                    onTrimRight = { deltaPx ->
                                        val deltaUs = ((deltaPx / zoomPxPerSec) * 1_000_000f * clip.speed.constantRate).toLong()
                                        onTrimClip(clip.id, clip.sourceInUs, clip.sourceOutUs + deltaUs)
                                    },
                                    onTrimEnd = {
                                        haptic(StudioHaptic.Confirm)
                                        onTrimFinished()
                                    },
                                    modifier = Modifier
                                        .offset { IntOffset(startPx.roundToInt(), 0) }
                                        .width(widthDp)
                                        .fillMaxHeight(),
                                )

                                // Transition button with generous hit box
                                if (track.kind == TrackKind.MAIN_VIDEO && clip.timelineStartUs > 0) {
                                    val hasTr = clip.transitionIn.transitionType != TransitionType.NONE
                                    Box(
                                        modifier = Modifier
                                            .offset { IntOffset((startPx - 24f).roundToInt(), 5) }
                                            .size(48.dp)
                                            .clickable {
                                                haptic(StudioHaptic.Tap)
                                                onSelectClip(clip.id)
                                                onOpenTransition(clip.id)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (hasTr) studio.playhead else MaterialTheme.colorScheme.surfaceContainerHighest)
                                                .border(1.dp, studio.hairline, RoundedCornerShape(6.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_transition),
                                                contentDescription = "Edit transition",
                                                tint = if (hasTr) studio.onPlayhead else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(12.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Hairline Film Amber razor playhead spanning all lanes
                val playheadX = leadPx + (playheadUs / 1_000_000f) * zoomPxPerSec
                Box(
                    modifier = Modifier
                        .offset { IntOffset(playheadX.roundToInt() - 1, 0) }
                        .width(2.dp)
                        .height(290.dp)
                        .background(studio.playhead),
                )
                Box(
                    modifier = Modifier
                        .offset { IntOffset(playheadX.roundToInt() - 6, 0) }
                        .size(width = 12.dp, height = 10.dp)
                        .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp))
                        .background(studio.playhead),
                )
            }
        }
    }
}

@Composable
private fun TimeRuler(
    totalSec: Int,
    pxPerSec: Float,
    onScrubToX: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val majorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    val minorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val stepSec = if (pxPerSec >= 100f) 1 else if (pxPerSec >= 55f) 2 else 5

    Box(
        modifier = modifier.pointerInput(pxPerSec) {
            detectHorizontalDragGestures { change, _ ->
                change.consume()
                onScrubToX(change.position.x)
            }
        },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            for (s in 0..totalSec) {
                val x = s * pxPerSec
                val isMajor = s % stepSec == 0
                val tickH = if (isMajor) 10.dp.toPx() else 5.dp.toPx()
                drawLine(
                    color = if (isMajor) majorColor else minorColor,
                    start = Offset(x, size.height - tickH),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
            }
        }
        val density = LocalDensity.current
        for (s in 0..totalSec step stepSec) {
            val x = (s * pxPerSec).roundToInt()
            Text(
                text = TimecodeFormatter.formatDurationShort(s * 1_000_000L),
                style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.offset { IntOffset(x + with(density) { 3.dp.roundToPx() }, 0) },
            )
        }
    }
}

@Composable
private fun ClipBlock(
    clip: Clip,
    kind: TrackKind,
    selected: Boolean,
    isLossless: Boolean,
    waveform: List<Float>,
    pxPerSec: Float,
    onClick: () -> Unit,
    onTrimLeft: (Float) -> Unit,
    onTrimRight: (Float) -> Unit,
    onTrimEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    val baseBg = when (kind) {
        TrackKind.MAIN_VIDEO -> MaterialTheme.colorScheme.surfaceContainerHigh
        TrackKind.OVERLAY -> Color(0xFF232B3A)
        TrackKind.TEXT -> Color(0xFF332A1B)
        TrackKind.STICKER -> Color(0xFF2E2233)
        TrackKind.AUDIO -> Color(0xFF142B23)
    }

    val isVisual = (kind == TrackKind.MAIN_VIDEO || kind == TrackKind.OVERLAY) && clip.sourcePath.isNotBlank()
    var frames by remember(clip.id, clip.sourcePath) { mutableStateOf<List<Bitmap>>(emptyList()) }
    LaunchedEffect(clip.id, clip.sourcePath) {
        if (isVisual) {
            frames = ThumbnailExtractor.getFilmstrip(
                path = clip.sourcePath,
                startUs = clip.sourceInUs,
                endUs = clip.sourceOutUs,
                count = ((clip.durationUs / 1_000_000f) * 0.9f).toInt().coerceIn(2, 8),
            )
        }
    }

    Box(
        modifier = modifier
            .padding(vertical = 2.dp, horizontal = 1.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(baseBg)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) studio.playhead else studio.hairline,
                shape = RoundedCornerShape(8.dp),
            )
            .clickable(onClick = onClick),
    ) {
        // Real video filmstrip thumbnails
        if (frames.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxSize()) {
                frames.forEach { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
            // Subtle dark scrim so clip title & waveform remain legible over frames
            Box(modifier = Modifier.fillMaxSize().background(Color(0x52000000)))
        }

        // Audio waveform + beat marker dots
        if (waveform.isNotEmpty() && (kind == TrackKind.AUDIO || kind == TrackKind.MAIN_VIDEO)) {
            val waveColor = if (kind == TrackKind.AUDIO) studio.lossless.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.45f)
            val beatColor = studio.playhead
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = size.width / max(1, waveform.size)
                val midY = if (kind == TrackKind.MAIN_VIDEO) size.height * 0.78f else size.height * 0.5f
                val maxAmp = if (kind == TrackKind.MAIN_VIDEO) size.height * 0.16f else size.height * 0.36f
                waveform.forEachIndexed { i, peak ->
                    val x = i * step + step * 0.5f
                    val h = max(2f, peak * maxAmp)
                    drawLine(
                        color = waveColor,
                        start = Offset(x, midY - h),
                        end = Offset(x, midY + h),
                        strokeWidth = max(1.5f, step * 0.52f),
                        cap = StrokeCap.Round,
                    )
                }
                val rawSpan = clip.rawSpanUs.coerceAtLeast(1L).toFloat()
                clip.audio.beatMarkersUs.forEach { beatUs ->
                    val frac = ((beatUs - clip.sourceInUs).toFloat() / rawSpan)
                    if (frac in 0f..1f) {
                        drawCircle(color = beatColor, radius = 2.2.dp.toPx(), center = Offset(frac * size.width, size.height - 4.dp.toPx()))
                    }
                }
            }
        }

        // Top emerald lossless eligibility rail
        if (isLossless) {
            Canvas(modifier = Modifier.fillMaxWidth().height(3.dp)) {
                drawRect(color = studio.lossless, size = Size(size.width, size.height))
            }
        }

        // Label + speed chip
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = if (selected) 16.dp else 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = clip.sourceName.ifBlank { "Clip" },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (kotlin.math.abs(clip.speed.constantRate - 1f) > 0.05f) {
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "%.1fx".format(clip.speed.constantRate),
                    style = TabularMonoStyle.copy(color = studio.playhead),
                )
            }
        }

        // Keyframe diamonds
        if (clip.keyframes.isNotEmpty()) {
            val dur = clip.durationUs.coerceAtLeast(1L).toFloat()
            Canvas(modifier = Modifier.fillMaxSize()) {
                clip.keyframes.forEach { kf ->
                    val x = (kf.timeUs / dur).coerceIn(0f, 1f) * size.width
                    drawCircle(color = studio.playhead, radius = 3.dp.toPx(), center = Offset(x, size.height - 6.dp.toPx()))
                }
            }
        }

        // Draggable left/right trim handles when selected
        if (selected && pxPerSec > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(14.dp)
                    .fillMaxHeight()
                    .background(studio.playhead, RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp))
                    .pointerInput(clip.id) {
                        detectHorizontalDragGestures(onDragEnd = onTrimEnd) { change, dragAmount ->
                            change.consume()
                            onTrimLeft(dragAmount)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.width(2.dp).height(18.dp).background(studio.onPlayhead, RoundedCornerShape(1.dp)))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(14.dp)
                    .fillMaxHeight()
                    .background(studio.playhead, RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp))
                    .pointerInput(clip.id) {
                        detectHorizontalDragGestures(onDragEnd = onTrimEnd) { change, dragAmount ->
                            change.consume()
                            onTrimRight(dragAmount)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.width(2.dp).height(18.dp).background(studio.onPlayhead, RoundedCornerShape(1.dp)))
            }
        }
    }
}
