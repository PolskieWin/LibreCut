package org.librecut

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.librecut.nativecore.Clip
import org.librecut.nativecore.ColorGrading
import org.librecut.nativecore.ExportStrategy
import org.librecut.nativecore.LosslessReport
import org.librecut.nativecore.NativeCore
import org.librecut.nativecore.Project
import org.librecut.nativecore.SpeedConfig
import org.librecut.nativecore.TimecodeFormatter
import org.librecut.nativecore.TrackKind

class LibreCutModelsTest {
    @Test
    fun timecodeFormatterProducesTabularStrings() {
        assertEquals("00:00.00", TimecodeFormatter.formatTabular(0L))
        assertEquals("00:12.34", TimecodeFormatter.formatTabular(12_340_000L))
        assertEquals("01:05.00", TimecodeFormatter.formatTabular(65_000_000L))
        assertEquals("1:01:01.50", TimecodeFormatter.formatTabular(3_661_500_000L))
    }

    @Test
    fun strategyBadgeFormatsAllThreeTiers() {
        assertEquals("Lossless", TimecodeFormatter.formatStrategyBadge(LosslessReport(strategy = ExportStrategy.PURE_LOSSLESS, losslessCopyRatio = 1f)))
        assertEquals("Smart 75%", TimecodeFormatter.formatStrategyBadge(LosslessReport(strategy = ExportStrategy.SMART_CUT, losslessCopyRatio = 0.75f)))
        assertEquals("GPU", TimecodeFormatter.formatStrategyBadge(LosslessReport(strategy = ExportStrategy.FULL_GPU_RENDER, losslessCopyRatio = 0f)))
    }

    @Test
    fun projectJsonRoundTripMatchesRustSchema() {
        val clip = Clip(
            id = "c1",
            sourcePath = "/data/user/0/org.librecut/files/media_cache/a.mp4",
            sourceName = "demo.mp4",
            timelineStartUs = 0L,
            sourceInUs = 1_000_000L,
            sourceOutUs = 5_000_000L,
            sourceDurationUs = 10_000_000L,
            speed = SpeedConfig(constantRate = 2f),
        )
        assertEquals(2_000_000L, clip.durationUs)
        assertTrue(ColorGrading().isNeutral)

        val proj = Project(
            id = "p1",
            name = "Demo",
            createdAtMs = 1L,
            updatedAtMs = 2L,
            tracks = Project.defaultTracks().map { if (it.kind == TrackKind.MAIN_VIDEO) it.copy(clips = listOf(clip)) else it },
        )
        val encoded = NativeCore.json.encodeToString(proj)
        assertTrue(encoded.contains("\"aspect_ratio\":\"9:16\""))
        assertTrue(encoded.contains("\"main_video\""))
        assertTrue(encoded.contains("\"source_width\":1080"))
        assertTrue(encoded.contains("\"rotation_deg\":0"))
        assertTrue(encoded.contains("\"ai_cutout_enabled\":false"))
        val decoded = NativeCore.json.decodeFromString<Project>(encoded)
        assertEquals(proj.id, decoded.id)
        assertEquals(2_000_000L, decoded.totalDurationUs)
    }
}
