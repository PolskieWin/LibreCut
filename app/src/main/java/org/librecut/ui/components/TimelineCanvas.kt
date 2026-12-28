package org.librecut.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.runtime.rememberUpdatedState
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
 * Fixed multi-track timeline addressing every v1.1.0 audit finding:
 * - Uses `rememberUpdatedState` + ViewModel delta methods (no stale trim/zoom closures)
 * - 2-finger-only pinch zoom so 1-finger horizontal scroll is never stolen
 * - DP-scaled transition button offset & aligned mute-column ruler spacer
 * - Light-theme safe clip text contrast
 * - Filmstrip thumbnails re-extracted when sourceInUs/sourceOutUs changes
 * - Scroll-follow anchored to actual viewport width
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
    onTrimDelta: (clipId: String, leftDeltaPx: Float, rightDeltaPx: Float, pxPerSec: Float) -> Unit,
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
    val latestZoom by rememberUpdatedState(zoomPxPerSec)
    val latestOnZoom by rememberUpdatedState(onZoomChange)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .pointerInput(Unit) {
                awaitEachGesture {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            val z = event.calculateZoom()
                            if (z != 1f) {
                                latestOnZoom(latestZoom * z)
                                event.changes.forEach { it.consume() }
                            }
                        } else if (event.changes.none { it.pressed }) {
                            break
                        }
                    }
                }
            },
    ) {
        val viewportPx = with(density) { (maxWidth - 48.dp).coerceAtLeast(100.dp).toPx() }
        LaunchedEffect(playheadUs, isPlaying) {
            if (isPlaying) {
                val phX = (leadPx + (playheadUs / 1_000_000f) * zoomPxPerSec).roundToInt()
                val margin = (viewportPx * 0.25f).roundToInt()
                if (phX < hScroll.value + margin || phX > hScroll.value + viewportPx.roundToInt() - margin) {
                    hScroll.scrollTo((phX - (viewportPx * 0.4f).roundToInt()).coerceAtLeast(0))
                }
            }
        }

        val rulerHeightDp = 32.dp
        Row(modifier = Modifier.fillMaxSize().verticalScroll(vScroll)) {
            // Left track mute column aligned cleanly with ruler + 4dp gap
            Column(
                modifier = Modifier
                    .width(48.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(top = rulerHeightDp + 4.dp, bottom = 8.dp),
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
                            .clickable { haptic(StudioHaptic.Tap); onToggleMute(track.id) },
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

            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(hScroll)
                    .padding(bottom = 8.dp)
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            val sec = ((pos.x - leadPx).coerceAtLeast(0f)) / latestZoom
                            onSeek((sec * 1_000_000f).toLong())
                            onSelectClip(null)
                        }
                    },
            ) {
                Column(
                    modifier = Modifier.width(contentWidthDp + leadPadDp * 2).padding(start = leadPadDp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TimeRuler(
                        totalSec = totalDurSec.toInt(),
                        pxPerSec = zoomPxPerSec,
                        onScrubToX = { xPx -> onSeek(((xPx / latestZoom).coerceAtLeast(0f) * 1_000_000f).toLong()) },
                        modifier = Modifier.fillMaxWidth().height(rulerHeightDp),
                    )

                    val halfHitPx = with(density) { 24.dp.toPx() }
                    project.tracks.forEach { track ->
                        val laneHeight = if (track.kind == TrackKind.MAIN_VIDEO) 58.dp else 48.dp
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(laneHeight)
                                .background(
                                    if (track.kind == TrackKind.MAIN_VIDEO) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
                                    RoundedCornerShape(8.dp),
                                ),
                        ) {
                            track.clips.forEach { clip ->
                                val startPx = (clip.timelineStartUs / 1_000_000f) * zoomPxPerSec
                                val widthPx = max(24f, (clip.durationUs / 1_000_000f) * zoomPxPerSec)
                                val widthDp = with(density) { widthPx.toDp() }
                                val isSelected = clip.id == selectedClipId
                                val isLossless = track.kind == TrackKind.MAIN_VIDEO && eligibleLosslessIds.contains(clip.id)

                                ClipBlock(
                                    clip = clip,
                                    kind = track.kind,
                                    selected = isSelected,
                                    isLossless = isLossless,
                                    waveform = waveforms[clip.id].orEmpty(),
                                    onClick = { haptic(StudioHaptic.Tap); onSelectClip(clip.id) },
                                    onTrimLeftPx = { dPx -> onTrimDelta(clip.id, dPx, 0f, latestZoom) },
                                    onTrimRightPx = { dPx -> onTrimDelta(clip.id, 0f, dPx, latestZoom) },
                                    onTrimEnd = { haptic(StudioHaptic.Confirm); onTrimFinished() },
                                    modifier = Modifier.offset { IntOffset(startPx.roundToInt(), 0) }.width(widthDp).fillMaxHeight(),
                                )

                                if (track.kind == TrackKind.MAIN_VIDEO && clip.timelineStartUs > 0) {
                                    val hasTr = clip.transitionIn.transitionType != TransitionType.NONE
                                    Box(
                                        modifier = Modifier
                                            .offset { IntOffset((startPx - halfHitPx).roundToInt(), with(density) { 5.dp.roundToPx() }) }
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
                val totalLanesH = 32.dp + 4.dp + 58.dp + (48.dp + 4.dp) * 4
                Box(modifier = Modifier.offset { IntOffset(playheadX.roundToInt() - 1, 0) }.width(2.dp).height(totalLanesH).background(studio.playhead))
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
    val latestOnScrub by rememberUpdatedState(onScrubToX)
    val majorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    val minorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val stepSec = if (pxPerSec >= 100f) 1 else if (pxPerSec >= 55f) 2 else 5

    Box(
        modifier = modifier.pointerInput(Unit) {
            detectHorizontalDragGestures { change, _ ->
                change.consume()
                latestOnScrub(change.position.x)
            }
        },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            for (s in 0..totalSec) {
                val x = s * pxPerSec
                val isMajor = s % stepSec == 0
                val tickH = if (isMajor) 12.dp.toPx() else 6.dp.toPx()
                drawLine(color = if (isMajor) majorColor else minorColor, start = Offset(x, size.height - tickH), end = Offset(x, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        val density = LocalDensity.current
        for (s in 0..totalSec step stepSec) {
            val x = (s * pxPerSec).roundToInt()
            Text(
                text = TimecodeFormatter.formatDurationShort(s * 1_000_000L),
                style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.offset { IntOffset(x + with(density) { 3.dp.roundToPx() }, with(density) { 4.dp.roundToPx() }) },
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
    onTrimLeftPx: (Float) -> Unit,
    onTrimRightPx: (Float) -> Unit,
    onTrimEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    val latestLeft by rememberUpdatedState(onTrimLeftPx)
    val latestRight by rememberUpdatedState(onTrimRightPx)
    val latestEnd by rememberUpdatedState(onTrimEnd)

    val baseBg = when (kind) {
        TrackKind.MAIN_VIDEO -> MaterialTheme.colorScheme.surfaceContainerHigh
        TrackKind.OVERLAY -> Color(0xFF232B3A)
        TrackKind.TEXT -> Color(0xFF332A1B)
        TrackKind.STICKER -> Color(0xFF2E2233)
        TrackKind.AUDIO -> Color(0xFF142B23)
    }

    val isVisual = (kind == TrackKind.MAIN_VIDEO || kind == TrackKind.OVERLAY) && clip.sourcePath.isNotBlank()
    val inBucket = clip.sourceInUs / 500_000L
    val outBucket = clip.sourceOutUs / 500_000L
    var frames by remember(clip.id, clip.sourcePath, inBucket, outBucket) { mutableStateOf<List<Bitmap>>(emptyList()) }
    LaunchedEffect(clip.id, clip.sourcePath, inBucket, outBucket) {
        if (isVisual) {
            frames = ThumbnailExtractor.getFilmstrip(
                path = clip.sourcePath,
                startUs = clip.sourceInUs,
                endUs = clip.sourceOutUs,
                count = ((clip.durationUs / 1_000_000f) * 0.9f).toInt().coerceIn(2, 8),
            )
        }
    }

    val labelColor = if (frames.isNotEmpty() || kind != TrackKind.MAIN_VIDEO) Color.White else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier
            .padding(vertical = 2.dp, horizontal = 1.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(baseBg)
            .border(width = if (selected) 2.dp else 1.dp, color = if (selected) studio.playhead else studio.hairline, shape = RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        if (frames.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxSize()) {
                frames.forEach { bmp ->
                    Image(bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
            Box(modifier = Modifier.fillMaxSize().background(Color(0x52000000)))
        }

        if (waveform.isNotEmpty() && (kind == TrackKind.AUDIO || kind == TrackKind.MAIN_VIDEO)) {
            val waveColor = if (kind == TrackKind.AUDIO) studio.lossless.copy(alpha = 0.85f) else labelColor.copy(alpha = 0.45f)
            val beatColor = studio.playhead
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = size.width / max(1, waveform.size)
                val midY = if (kind == TrackKind.MAIN_VIDEO) size.height * 0.78f else size.height * 0.5f
                val maxAmp = if (kind == TrackKind.MAIN_VIDEO) size.height * 0.16f else size.height * 0.36f
                waveform.forEachIndexed { i, peak ->
                    val x = i * step + step * 0.5f
                    val h = max(2f, peak * maxAmp)
                    drawLine(color = waveColor, start = Offset(x, midY - h), end = Offset(x, midY + h), strokeWidth = max(1.5f, step * 0.52f), cap = StrokeCap.Round)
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

        if (isLossless) {
            Canvas(modifier = Modifier.fillMaxWidth().height(3.dp)) { drawRect(color = studio.lossless, size = Size(size.width, size.height)) }
        }

        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = if (selected) 20.dp else 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = clip.sourceName.ifBlank { "Clip" }, style = MaterialTheme.typography.labelSmall, color = labelColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (kotlin.math.abs(clip.speed.constantRate - 1f) > 0.05f) {
                Spacer(Modifier.width(4.dp))
                Text(text = "%.1fx".format(clip.speed.constantRate), style = TabularMonoStyle.copy(color = studio.playhead))
            }
        }

        if (clip.keyframes.isNotEmpty()) {
            val dur = clip.durationUs.coerceAtLeast(1L).toFloat()
            Canvas(modifier = Modifier.fillMaxSize()) {
                clip.keyframes.forEach { kf ->
                    val x = (kf.timeUs / dur).coerceIn(0f, 1f) * size.width
                    drawCircle(color = studio.playhead, radius = 3.dp.toPx(), center = Offset(x, size.height - 6.dp.toPx()))
                }
            }
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(20.dp)
                    .fillMaxHeight()
                    .background(studio.playhead, RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp))
                    .pointerInput(clip.id) {
                        detectHorizontalDragGestures(onDragEnd = { latestEnd() }) { change, drag ->
                            change.consume()
                            latestLeft(drag)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Box(modifier = Modifier.width(2.5.dp).height(20.dp).background(studio.onPlayhead, RoundedCornerShape(2.dp))) }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(20.dp)
                    .fillMaxHeight()
                    .background(studio.playhead, RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp))
                    .pointerInput(clip.id) {
                        detectHorizontalDragGestures(onDragEnd = { latestEnd() }) { change, drag ->
                            change.consume()
                            latestRight(drag)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Box(modifier = Modifier.width(2.5.dp).height(20.dp).background(studio.onPlayhead, RoundedCornerShape(2.dp))) }
        }
    }
}
