package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Reads DESIGN.md itself (path injected by Gradle) so a token that drifts from the spec, or a spec value with no
 * token, turns this red without anyone copying numbers into the test by hand.
 */
class DesignSpecTokensTest {
    private val spec: String = File(System.getProperty("missy.designSpec") ?: "../../DESIGN.md").readText()

    private fun section(number: Int): String {
        val start = spec.indexOf("\n## $number.")
        val end = spec.indexOf("\n## ${number + 1}.", start + 1).takeIf { it > 0 } ?: spec.length
        check(start >= 0) { "DESIGN.md has no §$number" }
        return spec.substring(start, end)
    }

    private fun argb(hex: String, percent: Int?): Long {
        val alpha = percent?.let { (it * 255 / 100.0).roundToInt() } ?: 0xFF
        return (alpha.toLong() shl 24) or hex.toLong(16)
    }

    /** Every colour literal in §3, with `NN% #RRGGBB` read as alpha and RecordingColors' 「#RRGGBB（底 NN%）」 tint. */
    private fun specColours(): Set<Long> {
        val text = section(3)
        val values = Regex("""(?:(\d{1,3})%\s*)?#([0-9A-Fa-f]{6})""").findAll(text)
            .map { argb(it.groupValues[2], it.groupValues[1].toIntOrNull()) }
            .toMutableSet()
        Regex("""#([0-9A-Fa-f]{6})`?（底\s*`?(\d{1,3})%""").findAll(text).forEach {
            values += argb(it.groupValues[1], it.groupValues[2].toInt())
        }
        return values
    }

    private fun tokenColours(): Map<String, Long> =
        (missyColorTokens + recordingColorTokens.mapKeys { "recording.${it.key}" })
            .mapValues { it.value.toArgb().toLong() and 0xFFFFFFFFL }

    /** DESIGN.md §3 copied by hand, one full token name per value; a swapped or retyped token fails here. */
    private val designTable: Map<String, Long> = mapOf(
        "canvas" to 0xFFE9EBEC, "raised" to 0xFFFFFFFF, "raised.glass" to 0xCCFFFFFF,
        "nav.glass" to 0xB8FFFFFF, "nav.glassFallback" to 0xEBFFFFFF, "sunken" to 0xFFE0E3E4,
        "border.subtle" to 0xFFE2E5E6, "border.strong" to 0xFFD3D7D9, "border.ui" to 0xFF7D7C82,
        "text.primary" to 0xFF26222F, "text.secondary" to 0xFF595D61, "text.inverse" to 0xFFFFFFFF,
        "icon.muted" to 0xFF7D7C82, "pen" to 0xFF2F5FD0, "pen.tint" to 0xFFE8EEFC,
        "highlighter" to 0xFFEBB800, "highlighter.tint" to 0xFFFFF4C2, "highlighter.text" to 0xFF735600,
        "done" to 0xFF237A49, "done.tint" to 0xFFE6F3EC,
        "now" to 0xFFEC5216, "now.text" to 0xFFB23C0B, "now.tint" to 0xFFFFEDE5, "record" to 0xFFD42F25,
        "brand.1.ink" to 0xFF8A5426, "brand.1.tint" to 0xFFF6E9DC, "brand.2.ink" to 0xFF3B7354,
        "brand.2.tint" to 0xFFE3F0E8, "brand.3.ink" to 0xFF9A3F2E, "brand.3.tint" to 0xFFF5E3DF,
        "missy" to 0xFFA39DBC, "missy.tint" to 0xFFE9E6F0, "missy.glow" to 0xFFCFC8E6, "missy.blush" to 0xFFF4B9C1,
        "stack.1" to 0xFFF4F5F6, "stack.2" to 0xFFEEF0F1, "scrim" to 0x5C26222F,
        "sky.day.start" to 0xFFE3DDF2, "sky.day.end" to 0xFFEFE3EA,
        "sky.dusk.start" to 0xFFC9C0E4, "sky.dusk.end" to 0xFFE2CBD9,
    )

    private val recordingTable: Map<String, Long> = mapOf(
        "background" to 0xFF121215, "textPrimary" to 0xFFF4F4F5, "textSecondary" to 0xFFA1A1A8,
        "record" to 0xFFFF453A, "recordTint" to 0x29FF453A, "track" to 0xFF2A2A30,
        "secondaryButton" to 0xFF1E1E23, "secondaryBorder" to 0xFF34343B, "stopButton" to 0xFFF4F4F5,
    )

    private fun hex(map: Map<String, androidx.compose.ui.graphics.Color>) =
        map.mapValues { "%08X".format(it.value.toArgb().toLong() and 0xFFFFFFFFL) }

    @Test
    fun `each token name carries its own DESIGN colour`() {
        assertEquals(designTable.mapValues { "%08X".format(it.value) }, hex(missyColorTokens))
        assertEquals(recordingTable.mapValues { "%08X".format(it.value) }, hex(recordingColorTokens))
    }

    @Test
    fun `the hand-copied table still matches DESIGN section 3`() {
        val spec = specColours()
        val stale = (designTable + recordingTable.mapKeys { "recording.${it.key}" }).filterValues { it !in spec }
        assertTrue(stale.isEmpty(), "table values no longer in DESIGN §3: ${stale.mapValues { "%08X".format(it.value) }}")
    }

    @Test
    fun `every token colour is written in DESIGN section 3`() {
        val spec = specColours()
        val invented = tokenColours().filterValues { it !in spec }
        assertTrue(invented.isEmpty(), "tokens not in DESIGN §3: ${invented.mapValues { "%08X".format(it.value) }}")
    }

    @Test
    fun `every DESIGN section 3 colour has a token`() {
        val tokens = tokenColours().values.toSet()
        val missing = specColours().filter { it !in tokens }
        assertTrue(missing.isEmpty(), "DESIGN §3 colours without a token: ${missing.map { "%08X".format(it) }}")
    }

    @Test
    fun `every token name segment appears as a DESIGN section 3 token`() {
        val text = section(3)
        val named = Regex("`([a-zA-Z.0-9]+)`").findAll(text).flatMap { it.groupValues[1].split('.') }.toSet()
        val unknown = missyColorTokens.keys.filter { key ->
            key.split('.').filterNot { it in setOf("ink", "start", "end") }.any { it !in named }
        }
        assertTrue(unknown.isEmpty(), "token names not in DESIGN §3: $unknown")
    }

    @Test
    fun `icon muted and border ui share the spec value but only icon muted is reserved for icons`() {
        assertEquals(MissyColors.borderUi, MissyColors.iconMuted)
    }

    @Test
    fun `twelve type steps match DESIGN section 4 size line-height and weight`() {
        val text = section(4)
        val steps = Regex("""`([a-z.]+) (\d+)/(\d+)(?:（草稿 (\d+)）)?\s?(\d{3})`""").findAll(text).toList()
        assertEquals(12, steps.size, "DESIGN §4 should list 12 type steps")
        val byName = MissyType.scale.toMap()
        steps.forEach { match ->
            val (name, size, line, draft, weight) = match.destructured
            val style = byName[name] ?: error("no MissyType for $name")
            assertEquals(size.toFloat(), style.fontSize.value, name)
            assertEquals(line.toFloat(), style.lineHeight.value, name)
            assertEquals(weight.toInt(), style.fontWeight?.weight, name)
            assertEquals("tnum", style.fontFeatureSettings, "$name must enable tabular numerals")
            if (draft.isNotEmpty()) assertEquals(draft.toFloat(), MissyType.bodyDraft.lineHeight.value)
        }
        assertEquals(steps.map { it.groupValues[1] }, MissyType.scale.map { it.first })
    }

    @Test
    fun `spacing scale is exactly the eight DESIGN steps`() {
        val listed = Regex("""\*\*`([\d, ]+)dp`\*\*""").find(section(4))?.groupValues?.get(1)
            ?.split(",")?.map { it.trim().toFloat() } ?: error("DESIGN §4 spacing list not found")
        assertEquals(listed, MissySpacing.scale.map { it.value })
    }

    @Test
    fun `radii and sizes are values DESIGN names`() {
        val radiusText = section(4)
        listOf(
            MissyRadii.hero, MissyRadii.card, MissyRadii.cell, MissyRadii.row,
            MissyRadii.compactMin, MissyRadii.compactMax, MissyRadii.chip,
        ).forEach { radius ->
            val n = radius.value.toInt().toString()
            assertTrue(Regex("""`$n(~\d+)?`|`\d+~$n`""").containsMatchIn(radiusText), "radius $n not in DESIGN §4")
        }
        val sheet = section(5)
        assertTrue("`36×4dp`" in sheet && "`24dp` 頂圓角" in sheet && "110dp" in sheet && "48dp 關閉" in sheet)
        assertEquals(36f, MissySizes.sheetHandleWidth.value)
        assertEquals(4f, MissySizes.sheetHandleHeight.value)
        assertEquals(110f, MissySizes.sheetDismissDrag.value)
        assertTrue("留底 `112dp`" in radiusText && "留底 `88dp`" in radiusText)
        assertEquals(112f, MissySizes.actionBarClearance.value)
        assertEquals(88f, MissySizes.entryClearance.value)
        assertTrue("heightIn(min = 36.dp)" in radiusText && "48×48dp" in radiusText)
        assertEquals(36f, MissySizes.smallPillMinHeight.value)
        assertEquals(48f, MissySizes.minTouch.value)
    }

    @Test
    fun `pill hit areas are at least 48dp and only the small pill has a fixed corner`() {
        PillSize.entries.forEach { size -> assertTrue(maxOf(size.minHeight, MissySizes.minTouch).value >= 48f) }
        val density = Density(1f)
        fun radius(size: PillSize, height: Float) =
            (RoundedCornerShape(size.corner).createOutline(Size(240f, height), LayoutDirection.Ltr, density) as Outline.Rounded)
                .roundRect.topLeftCornerRadius.x
        // §4: main and secondary pills are full capsules at any height; the small pill keeps 18dp.
        assertEquals(24f, radius(PillSize.Large, 48f))
        assertEquals(48f, radius(PillSize.Large, 96f))
        assertEquals(18f, radius(PillSize.Small, 36f))
        assertEquals(18f, radius(PillSize.Small, 72f))
        assertEquals(36f, PillSize.Small.minHeight.value)
        assertEquals(48f, PillSize.Large.minHeight.value)
    }

    @Test
    fun `exactly four shadow sites exist`() {
        assertEquals(4, MissyShadowSite.entries.size)
    }

    @Test
    fun `theme never takes dynamic colour and maps the fixed palette`() {
        assertEquals(MissyColors.canvas, missyColorScheme.background)
        assertEquals(MissyColors.raised, missyColorScheme.surface)
        assertEquals(missyColorScheme.surface, missyColorScheme.surfaceTint)
        assertEquals(MissyColors.textPrimary, missyColorScheme.primary)
    }
}
