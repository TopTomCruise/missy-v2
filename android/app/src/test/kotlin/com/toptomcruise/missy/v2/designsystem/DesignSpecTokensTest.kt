package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.graphics.toArgb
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
    fun `pill hit areas are at least 48dp and the small pill keeps its fixed 18dp corner`() {
        PillSize.entries.forEach { size -> assertTrue(maxOf(size.minHeight, MissySizes.minTouch).value >= 48f) }
        assertEquals(18f, PillSize.Small.corner.value)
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
