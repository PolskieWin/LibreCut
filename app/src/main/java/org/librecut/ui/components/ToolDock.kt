package org.librecut.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.librecut.R
import org.librecut.ui.theme.StudioHaptic
import org.librecut.ui.theme.rememberHaptics

data class ToolAction(
    val id: String,
    val label: String,
    @DrawableRes val icon: Int,
    val isActive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Material 3 Expressive bottom toolbar using pill/squircle tonal Surfaces with
 * proper ripples, haptics, and >= 48dp touch targets.
 */
@Composable
fun ToolDock(
    actions: List<ToolAction>,
    modifier: Modifier = Modifier,
) {
    val haptic = rememberHaptics()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .navigationBarsPadding()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { action ->
            Surface(
                onClick = {
                    haptic(StudioHaptic.Tap)
                    action.onClick()
                },
                shape = if (action.isActive) RoundedCornerShape(16.dp) else RoundedCornerShape(12.dp),
                color = if (action.isActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = if (action.isActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.widthIn(min = 56.dp).height(56.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        painter = painterResource(action.icon),
                        contentDescription = action.label,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = action.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

object ToolDockFactory {
    fun rootActions(
        onAddMedia: () -> Unit,
        onSplit: () -> Unit,
        onAudio: () -> Unit,
        onText: () -> Unit,
        onSticker: () -> Unit,
        onOverlay: () -> Unit,
        onEffects: () -> Unit,
        onFilters: () -> Unit,
        onAdjust: () -> Unit,
        onCanvas: () -> Unit,
    ): List<ToolAction> = listOf(
        ToolAction("media", "Media", R.drawable.ic_add, onClick = onAddMedia),
        ToolAction("split", "Split", R.drawable.ic_split, onClick = onSplit),
        ToolAction("audio", "Audio", R.drawable.ic_audio, onClick = onAudio),
        ToolAction("text", "Text", R.drawable.ic_text, onClick = onText),
        ToolAction("overlay", "Overlay", R.drawable.ic_layers, onClick = onOverlay),
        ToolAction("effects", "Effects", R.drawable.ic_effects, onClick = onEffects),
        ToolAction("filters", "Filters", R.drawable.ic_filter, onClick = onFilters),
        ToolAction("adjust", "Adjust", R.drawable.ic_tune, onClick = onAdjust),
        ToolAction("sticker", "Stickers", R.drawable.ic_chroma, onClick = onSticker),
        ToolAction("canvas", "Ratio", R.drawable.ic_canvas, onClick = onCanvas),
    )

    fun clipActions(
        onSplit: () -> Unit,
        onSpeed: () -> Unit,
        onVolume: () -> Unit,
        onAdjust: () -> Unit,
        onFilters: () -> Unit,
        onEffects: () -> Unit,
        onTransition: () -> Unit,
        onMask: () -> Unit,
        onChroma: () -> Unit,
        onKeyframe: () -> Unit,
        onReverse: () -> Unit,
        onFreeze: () -> Unit,
        onDuplicate: () -> Unit,
        onDelete: () -> Unit,
        onBack: () -> Unit,
    ): List<ToolAction> = listOf(
        ToolAction("back", "Done", R.drawable.ic_back, isActive = true, onClick = onBack),
        ToolAction("split", "Split", R.drawable.ic_split, onClick = onSplit),
        ToolAction("speed", "Speed", R.drawable.ic_speed, onClick = onSpeed),
        ToolAction("audio", "Audio", R.drawable.ic_volume, onClick = onVolume),
        ToolAction("adjust", "Adjust", R.drawable.ic_tune, onClick = onAdjust),
        ToolAction("filters", "Filters", R.drawable.ic_filter, onClick = onFilters),
        ToolAction("effects", "Effects", R.drawable.ic_effects, onClick = onEffects),
        ToolAction("transition", "Transit", R.drawable.ic_transition, onClick = onTransition),
        ToolAction("mask", "Mask", R.drawable.ic_mask, onClick = onMask),
        ToolAction("chroma", "Chroma", R.drawable.ic_chroma, onClick = onChroma),
        ToolAction("keyframe", "Key", R.drawable.ic_keyframe, onClick = onKeyframe),
        ToolAction("reverse", "Reverse", R.drawable.ic_reverse, onClick = onReverse),
        ToolAction("freeze", "Freeze", R.drawable.ic_freeze, onClick = onFreeze),
        ToolAction("duplicate", "Copy", R.drawable.ic_duplicate, onClick = onDuplicate),
        ToolAction("delete", "Delete", R.drawable.ic_delete, onClick = onDelete),
    )
}
