package org.librecut.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.librecut.R
import org.librecut.nativecore.Clip
import org.librecut.nativecore.Project
import org.librecut.nativecore.TimecodeFormatter
import org.librecut.nativecore.TrackKind
import org.librecut.nativecore.TransitionType
import org.librecut.ui.theme.LocalStudioColors
import org.librecut.ui.theme.TabularMonoStyle
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Multi-track pinch-zoom CapCut-style timeline with:
 * - Timecode ruler (tabular mono)
 * - Main Video track with emerald lossless-eligibility rail & transition indicators
 * - Overlay, Text, Sticker, and Audio waveform tracks with beat-marker ticks
 * - Centered Film Amber razor playhead
 */
@Composable
fun TimelineCanvas(
    project: Project,
    selectedClipId: String?,
    eligibleLosslessIds: Set<String>,
    waveforms: Map<String, List<Float>>,
    playheadUs: Long,
    zoomPxPerSec: Float,
    onSeek: (Long) -> Unit,
    onSelectClip: (String?) -> Unit,
    onZoomChange: (Float) -> Unit,
    onToggleMute: (String) -> Unit,
    onOpenTransition: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    val density = LocalDensity.current
    val totalDurSec = max(10f, (project.totalDurationUs / 1_000_000f) + 4f)
    val contentWidthDp = with(density) { (totalDurSec * zoomPxPerSec).toDp() }
    val scrollState = rememberScrollState()
    val leadPadDp = 16.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .pointerInput(zoomPxPerSec) {
                detectTransformGestures { _, _, zoom, _ ->
                    if (zoom != 1f) {
                        onZoomChange(zoomPxPerSec * zoom)
                    }
                }
            },
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Fixed left track headers
            Column(
                modifier = Modifier
                    .width(44.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(top = 24.dp),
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
                    val trackH = if (track.kind == TrackKind.MAIN_VIDEO) 56.dp else 36.dp
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(trackH)
                            .clickable { onToggleMute(track.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = "${track.name} mute toggle",
                            tint = if (track.muted) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Scrollable multi-track lanes + ruler
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(scrollState)
                    .pointerInput(zoomPxPerSec) {
                        detectTapGestures { pos ->
                            val leadPx = with(density) { leadPadDp.toPx() }
                            val sec = ((pos.x - leadPx).coerceAtLeast(0f)) / zoomPxPerSec
                            onSeek((sec * 1_000_000f).toLong())
                            onSelectClip(null)
                        }
                    },
            ) {
                Column(
                    modifier = Modifier
                        .width(contentWidthDp + leadPadDp * 2)
                        .fillMaxHeight()
                        .padding(start = leadPadDp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Timecode ruler
                    TimeRuler(
                        totalSec = totalDurSec.toInt(),
                        pxPerSec = zoomPxPerSec,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp),
                    )

                    // Tracks
                    project.tracks.forEach { track ->
                        val laneHeight = if (track.kind == TrackKind.MAIN_VIDEO) 56.dp else 36.dp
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
                                    RoundedCornerShape(6.dp),
                                ),
                        ) {
                            track.clips.forEach { clip ->
                                val startPx = (clip.timelineStartUs / 1_000_000f) * zoomPxPerSec
                                val widthPx = max(36f, (clip.durationUs / 1_000_000f) * zoomPxPerSec)
                                val widthDp = with(density) { widthPx.toDp() }
                                val isSelected = clip.id == selectedClipId
                                val isLossless = track.kind == TrackKind.MAIN_VIDEO && eligibleLosslessIds.contains(clip.id)

                                ClipBlock(
                                    clip = clip,
                                    kind = track.kind,
                                    selected = isSelected,
                                    isLossless = isLossless,
                                    waveform = waveforms[clip.id].orEmpty(),
                                    onClick = { onSelectClip(clip.id) },
                                    modifier = Modifier
                                        .offset { IntOffset(startPx.roundToInt(), 0) }
                                        .width(widthDp)
                                        .fillMaxHeight(),
                                )

                                // Transition indicator chip at clip start for main video track
                                if (track.kind == TrackKind.MAIN_VIDEO && clip.timelineStartUs > 0) {
                                    val hasTr = clip.transitionIn.transitionType != TransitionType.NONE
                                    Box(
                                        modifier = Modifier
                                            .offset { IntOffset((startPx - 10f).roundToInt(), 18) }
                                            .size(20.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(
                                                if (hasTr) studio.playhead else MaterialTheme.colorScheme.surfaceContainerHighest,
                                            )
                                            .border(1.dp, studio.hairline, RoundedCornerShape(4.dp))
                                            .clickable {
                                                onSelectClip(clip.id)
                                                onOpenTransition(clip.id)
                                            },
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

                // Hairline razor playhead spanning all lanes
                val playheadX = with(density) { leadPadDp.toPx() } + (playheadUs / 1_000_000f) * zoomPxPerSec
                Box(
                    modifier = Modifier
                        .offset { IntOffset(playheadX.roundToInt() - 1, 0) }
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(studio.playhead),
                )
                Box(
                    modifier = Modifier
                        .offset { IntOffset(playheadX.roundToInt() - 5, 0) }
                        .size(width = 10.dp, height = 8.dp)
                        .clip(RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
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
    modifier: Modifier = Modifier,
) {
    val majorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val minorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
    val stepSec = if (pxPerSec >= 100f) 1 else if (pxPerSec >= 55f) 2 else 5

    Box(modifier = modifier) {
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    val baseBg = when (kind) {
        TrackKind.MAIN_VIDEO -> MaterialTheme.colorScheme.surfaceContainerHigh
        TrackKind.OVERLAY -> Color(0xFF232833)
        TrackKind.TEXT -> Color(0xFF2B251B)
        TrackKind.STICKER -> Color(0xFF28202B)
        TrackKind.AUDIO -> Color(0xFF162823)
    }
    val borderColor = when {
        selected -> studio.playhead
        else -> studio.hairline
    }

    Box(
        modifier = modifier
            .padding(vertical = 2.dp, horizontal = 1.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(baseBg)
            .border(width = if (selected) 2.dp else 1.dp, color = borderColor, shape = RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
    ) {
        if (waveform.isNotEmpty() && (kind == TrackKind.AUDIO || kind == TrackKind.MAIN_VIDEO)) {
            val waveColor = if (kind == TrackKind.AUDIO) studio.lossless.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
            val beatColor = studio.playhead
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = size.width / max(1, waveform.size)
                val midY = if (kind == TrackKind.MAIN_VIDEO) size.height * 0.78f else size.height * 0.5f
                val maxAmp = if (kind == TrackKind.MAIN_VIDEO) size.height * 0.16f else size.height * 0.38f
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
                // Beat marker ticks
                val dur = clip.durationUs.coerceAtLeast(1L).toFloat()
                clip.audio.beatMarkersUs.forEach { beatUs ->
                    val frac = ((beatUs - clip.sourceInUs).toFloat() / dur)
                    if (frac in 0f..1f) {
                        val bx = frac * size.width
                        drawCircle(color = beatColor, radius = 2.dp.toPx(), center = Offset(bx, size.height - 4.dp.toPx()))
                    }
                }
            }
        }

        // Top emerald rail indicating zero-reencode lossless eligibility on main track clips
        if (isLossless) {
            Canvas(modifier = Modifier.fillMaxWidth().height(2.dp)) {
                drawRect(color = studio.lossless, size = Size(size.width, size.height))
            }
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = clip.sourceName.ifBlank { "Clip" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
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

        // Keyframe diamonds along bottom edge
        if (clip.keyframes.isNotEmpty()) {
            val dur = clip.durationUs.coerceAtLeast(1L).toFloat()
            Canvas(modifier = Modifier.fillMaxSize()) {
                clip.keyframes.forEach { kf ->
                    val x = (kf.timeUs / dur).coerceIn(0f, 1f) * size.width
                    val y = size.height - 6.dp.toPx()
                    drawCircle(color = studio.playhead, radius = 3.dp.toPx(), center = Offset(x, y))
                }
            }
        }
    }
}
