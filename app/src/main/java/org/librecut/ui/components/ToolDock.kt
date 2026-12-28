package org.librecut.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.librecut.R

data class ToolAction(
    val id: String,
    val label: String,
    @DrawableRes val icon: Int,
    val isActive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Quiet bottom tool dock matching CapCut's root vs clip-selected editing ergonomics.
 * Every button preserves at least 48x48dp touch area and uses a single vector icon set.
 */
@Composable
fun ToolDock(
    actions: List<ToolAction>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { action ->
            Column(
                modifier = Modifier
                    .widthIn(min = 56.dp)
                    .height(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (action.isActive) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
                    )
                    .clickable(onClick = action.onClick)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    painter = painterResource(action.icon),
                    contentDescription = action.label,
                    tint = if (action.isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = action.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (action.isActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
        ToolAction("back", "Done", R.drawable.ic_back, onClick = onBack),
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
