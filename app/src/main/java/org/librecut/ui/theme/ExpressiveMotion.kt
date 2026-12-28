package org.librecut.ui.theme

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class StudioHaptic { Tick, Tap, Confirm, Start, Stop, LongPress }

fun View.studioHaptic(kind: StudioHaptic) {
    val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val constant = when (kind) {
        StudioHaptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
        StudioHaptic.Tap -> HapticFeedbackConstants.KEYBOARD_TAP
        StudioHaptic.LongPress -> HapticFeedbackConstants.LONG_PRESS
        StudioHaptic.Confirm -> if (r) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
        StudioHaptic.Start -> if (r) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.KEYBOARD_TAP
        StudioHaptic.Stop -> if (r) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.KEYBOARD_TAP
    }
    performHapticFeedback(constant)
}

@Composable
fun rememberHaptics(): (StudioHaptic) -> Unit {
    val view = LocalView.current
    return remember(view) { { kind -> view.studioHaptic(kind) } }
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

@Composable
fun Modifier.statePulse(key: Any?, squash: Float = 0.94f): Modifier {
    val scale = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val reduced = rememberReducedMotion()
    val first = remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first.value) {
            first.value = false
            return@LaunchedEffect
        }
        if (reduced) return@LaunchedEffect
        scale.snapTo(squash)
        scale.animateTo(1f, spec)
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

private class RollDir(var last: String, var dir: Int)

@Composable
fun DigitRoll(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val holder = remember { RollDir(text, 1) }
    val dir = remember(text) {
        val a = holder.last.filter(Char::isDigit).toLongOrNull()
        val b = text.filter(Char::isDigit).toLongOrNull()
        holder.dir = if (a == null || b == null || b >= a) 1 else -1
        holder.last = text
        holder.dir
    }
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val reduced = rememberReducedMotion()
    Row(modifier.clearAndSetSemantics { contentDescription = text }) {
        text.forEachIndexed { idx, ch ->
            val fromRight = text.length - 1 - idx
            key(fromRight) {
                AnimatedContent(
                    targetState = ch,
                    transitionSpec = {
                        val t = if (reduced) {
                            fadeIn(effects) togetherWith fadeOut(effects)
                        } else {
                            (slideInVertically(spatial) { h -> h * dir / 2 } + fadeIn(tween(80))) togetherWith
                                (slideOutVertically(tween(110, easing = FastOutSlowInEasing)) { h -> -h * dir / 2 } + fadeOut(tween(80)))
                        }
                        t using SizeTransform(clip = true)
                    },
                    label = "digitRoll",
                ) { target ->
                    Text(text = target.toString(), style = style)
                }
            }
        }
    }
}

/**
 * Tactile Material 3 Expressive rotary drum dial with spatial spring snap and haptic detents.
 */
@Composable
fun RotaryDial(
    value: Int,
    onValueChange: (Int) -> Unit,
    onChangeFinished: () -> Unit = {},
    range: IntRange,
    modifier: Modifier = Modifier,
    contentDescription: String = "",
    height: Dp = 64.dp,
    stepRadians: Float = 0.085f,
    majorEvery: Int = 5,
) {
    val haptic = rememberHaptics()
    val scope = rememberCoroutineScope()
    val position = remember { Animatable(value.toFloat()) }
    var dragPosition by remember { mutableFloatStateOf(value.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var lastEmitted by remember { mutableIntStateOf(value) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    val snap = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val settle = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onChangeFinished)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val ridge = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.secondary
    val lo = range.first.toFloat()
    val hi = range.last.toFloat()

    LaunchedEffect(value) {
        if (value != lastEmitted) {
            lastEmitted = value
            position.animateTo(value.toFloat(), settle)
        }
    }

    fun emit(v: Float) {
        val stepped = v.roundToInt().coerceIn(range)
        if (stepped != lastEmitted) {
            lastEmitted = stepped
            haptic(StudioHaptic.Tick)
            currentOnChange(stepped)
        }
    }

    val density = LocalDensity.current
    val edgePadPx = with(density) { 8.dp.toPx() }
    fun pxPerStep() = ((widthPx / 2f - edgePadPx) * stepRadians).coerceAtLeast(1f)

    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(18.dp))
            .background(track)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                this.contentDescription = contentDescription
                stateDescription = value.toString()
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), lo..hi, (range.last - range.first - 1).coerceAtLeast(0))
                setProgress { target ->
                    val stepped = target.roundToInt().coerceIn(range)
                    scope.launch { position.animateTo(stepped.toFloat(), snap) }
                    emit(stepped.toFloat())
                    currentOnFinished()
                    true
                }
            }
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta ->
                    dragPosition = (dragPosition - delta / pxPerStep()).coerceIn(lo, hi)
                    emit(dragPosition)
                },
                onDragStarted = {
                    scope.launch { position.stop() }
                    dragPosition = position.value
                    dragging = true
                },
                onDragStopped = { velocity ->
                    scope.launch {
                        position.snapTo(dragPosition)
                        dragging = false
                        val stepsPerSecond = -velocity / pxPerStep()
                        val target = (dragPosition + stepsPerSecond * 0.1f).roundToInt().coerceIn(range)
                        position.animateTo(target.toFloat(), snap, initialVelocity = stepsPerSecond)
                        emit(target.toFloat())
                        currentOnFinished()
                    }
                },
            ),
    ) {
        val pos = if (dragging) dragPosition else position.value
        val radius = size.width / 2f - 8.dp.toPx()
        val centreX = size.width / 2f
        val visible = ceil((PI / 2) / stepRadians).toInt()
        val centre = pos.roundToInt()
        for (i in (centre - visible)..(centre + visible)) {
            if (i < range.first || i > range.last) continue
            val theta = (i - pos) * stepRadians
            if (abs(theta) >= PI / 2) continue
            val depth = cos(theta)
            val major = i % majorEvery == 0
            val near = abs(i - pos) < 0.5f
            val w = (1f + depth * (if (major) 2.2f else 1.4f)).dp.toPx()
            val h = size.height * (if (major) 0.48f else 0.28f)
            drawRoundRect(
                color = if (near) accent else ridge.copy(alpha = 0.2f + 0.65f * depth * depth),
                topLeft = Offset(centreX + radius * sin(theta) - w / 2f, (size.height - h) / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2f),
            )
        }
        drawCircle(accent, radius = 3.dp.toPx(), center = Offset(centreX, size.height - 8.dp.toPx()))
    }
}
