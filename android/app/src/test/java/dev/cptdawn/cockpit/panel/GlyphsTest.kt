package dev.cptdawn.cockpit.panel

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class GlyphsTest {
    @Test
    fun aNerdFontGlyphIsSetInTheOneFaceAndWeightThatCarryIt() {
        // Only the mono face's regular weight keeps Nerd Fonts' glyphs (android/fonts/README.md),
        // so a glyph inside medium or semi-bold text must not take that text's weight.
        val text = withGlyphs("3/3 \uDB82\uDD89 0")
        val span = text.spanStyles.single()
        assertEquals(4 until 6, span.start until span.end)
        assertEquals(Faces.mono, span.item.fontFamily)
        assertEquals(FontWeight.Normal, span.item.fontWeight)
    }
}
