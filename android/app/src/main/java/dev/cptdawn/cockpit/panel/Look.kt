package dev.cptdawn.cockpit.panel

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.cptdawn.cockpit.ControlState
import dev.cptdawn.cockpit.R
import dev.cptdawn.cockpit.Tone
import dev.cptdawn.cockpit.pick

/**
 * Smoked-glass instrument: the colour roles of the panel, tied to Nebula Cockpit. Mint is the one
 * accent; cyan, amber and crit carry status the way a cockpit does; violet is only a series colour.
 * Nothing is pure white, for the LCD's sake.
 */
object Palette {
    val void = Color(0xFF03060B)
    val deep = Color(0xFF0A1220)
    val glassTop = Color(0xFF111C2B)
    val glassBottom = Color(0xFF0A121D)
    val outline = Color(0xFF9AA9BC)
    val text = Color(0xFFE6EEF7)
    val dim = Color(0xFFA7B1C6)
    val muted = Color(0xFF6C7691)
    val faint = Color(0xFF2A3446)
    val mint = Color(0xFF4CF5B5)
    val cyan = Color(0xFF5AD7FF)
    val violet = Color(0xFFA58BFF)
    val amber = Color(0xFFFFB86C)
    val crit = Color(0xFFFF5C7A)
}

/** A tone's colour, for #9's alerts and the feed's words alike. */
fun Tone.color(): Color =
    when (this) {
        Tone.OK -> Palette.mint
        Tone.BUSY -> Palette.cyan
        Tone.WARN -> Palette.amber
        Tone.CRITICAL -> Palette.crit
        Tone.MUTED -> Palette.dim
    }

/** The three bundled faces (SIL OFL, see android/fonts): display numerals, labels, telemetry. */
object Faces {
    val display = FontFamily(Font(R.font.space_grotesk_light, FontWeight.Light), Font(R.font.space_grotesk_medium, FontWeight.Medium))
    val body = FontFamily(Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_medium, FontWeight.Medium), Font(R.font.inter_semibold, FontWeight.SemiBold))

    /** JetBrains Mono, patched by Nerd Fonts: it also carries the factory's glyphs. */
    val mono = FontFamily(Font(R.font.jetbrains_mono_regular, FontWeight.Normal), Font(R.font.jetbrains_mono_medium, FontWeight.Medium))
}

/** The type scale, in design dp (the frame pins sp to dp): glance tier, reading tier, reference tier. */
object Type {
    private const val TABULAR = "tnum"
    val clock = TextStyle(fontFamily = Faces.display, fontWeight = FontWeight.Light, fontSize = 74.sp, letterSpacing = (-0.03).em, fontFeatureSettings = TABULAR, color = Palette.text)
    val hero = TextStyle(fontFamily = Faces.display, fontWeight = FontWeight.Medium, fontSize = 46.sp, letterSpacing = (-0.02).em, fontFeatureSettings = TABULAR, color = Palette.text)
    val heroUnit = TextStyle(fontFamily = Faces.display, fontWeight = FontWeight.Medium, fontSize = 20.sp, color = Palette.dim)
    val reading = TextStyle(fontFamily = Faces.display, fontWeight = FontWeight.Medium, fontSize = 20.sp, fontFeatureSettings = TABULAR, color = Palette.text)
    val title = TextStyle(fontFamily = Faces.display, fontWeight = FontWeight.Medium, fontSize = 22.sp, color = Palette.text)
    val value = TextStyle(fontFamily = Faces.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = Palette.text)
    val unit = TextStyle(fontFamily = Faces.mono, fontWeight = FontWeight.Normal, fontSize = 11.sp, color = Palette.muted)
    val label = TextStyle(fontFamily = Faces.body, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 0.14.em, color = Palette.dim)
    val body = TextStyle(fontFamily = Faces.body, fontWeight = FontWeight.Medium, fontSize = 14.sp, fontFeatureSettings = TABULAR, color = Palette.dim)
    val feed = TextStyle(fontFamily = Faces.body, fontWeight = FontWeight.Normal, fontSize = 12.sp, fontFeatureSettings = TABULAR, color = Palette.dim)
    val feedValue = TextStyle(fontFamily = Faces.mono, fontWeight = FontWeight.Normal, fontSize = 12.sp, color = Palette.text)
    val small = TextStyle(fontFamily = Faces.mono, fontWeight = FontWeight.Normal, fontSize = 11.sp, color = Palette.muted)
}

/** True for a code point in the private-use planes, where Nerd Fonts keeps its glyphs. */
private fun isGlyph(codePoint: Int): Boolean = codePoint in 0xE000..0xF8FF || codePoint >= 0xF0000

/** Walks [text] a code point at a time: each one's [start, end) in the string, and whether it is a Nerd Font glyph. */
private inline fun forEachCodePoint(text: String, each: (start: Int, end: Int, glyph: Boolean) -> Unit) {
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        val end = i + Character.charCount(codePoint)
        each(i, end, isGlyph(codePoint))
        i = end
    }
}

/** Only the mono face's regular weight keeps Nerd Fonts' glyphs (see android/fonts/README.md). */
private val GLYPH = SpanStyle(fontFamily = Faces.mono, fontWeight = FontWeight.Normal)

/**
 * [text] cut at its Nerd Font glyphs: each glyph a piece of its own, and the text between them a
 * piece with its spaces trimmed, so "1/1 \uDB82\uDD89 0" is "1/1", the monitor and "0". Blank pieces are dropped.
 */
fun glyphPieces(text: String): List<String> {
    val pieces = ArrayList<String>()
    var run = StringBuilder()
    fun endRun() {
        if (run.isNotBlank()) pieces.add(run.toString().trim())
        run = StringBuilder()
    }
    forEachCodePoint(text) { start, end, glyph ->
        if (glyph) {
            endRun()
            pieces.add(text.substring(start, end))
        } else {
            run.append(text, start, end)
        }
    }
    endRun()
    return pieces
}

/** Whether [piece] is one Nerd Font glyph. */
fun isGlyph(piece: String): Boolean = piece.isNotEmpty() && piece.length == Character.charCount(piece.codePointAt(0)) && isGlyph(piece.codePointAt(0))

/**
 * [text] with each Nerd Font glyph set in [Faces.mono], the one face that carries them, so a
 * factory label like "3/3 \uDB82\uDD89 0" draws its icons in whatever face the rest uses.
 */
fun withGlyphs(text: String): AnnotatedString =
    buildAnnotatedString {
        forEachCodePoint(text) { start, end, glyph -> if (glyph) withStyle(GLYPH) { append(text, start, end) } else append(text, start, end) }
    }

/** A Control's colour: red while it flashes, [pending] while it waits, else [idle]'s for the Snapshot's state. */
inline fun ControlState.tint(pending: Color, idle: () -> Color): Color = pick(pending, Palette.crit, idle)
