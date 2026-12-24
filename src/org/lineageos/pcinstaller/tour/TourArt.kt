package org.lineageos.pcinstaller.tour

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import org.lineageos.pcinstaller.R

// The tour's illustrations, drawn in a 400 x 360 box with the theme's colors, so they follow the wallpaper and the
// dark theme like the rest of the window. The first and the last page show the installer's capybara.

private const val ART_WIDTH = 400f
private const val ART_HEIGHT = 360f

/** The colors an illustration uses, named after their role. */
enum class Ink {
    BACKDROP, SURFACE, SURFACE_2, SURFACE_3, PRIMARY, PRIMARY_SOFT, ON_PRIMARY, ON_PRIMARY_SOFT, ACCENT, ACCENT_SOFT,
    TEXT, OK, TERMINAL, TERMINAL_TEXT,
}

private val INKS: Map<Ink, (ColorScheme, Boolean) -> Color> = mapOf(
    Ink.BACKDROP to { c, _ -> lerp(c.primaryContainer, c.surface, 0.7f) },
    Ink.SURFACE to { c, _ -> c.surface },
    Ink.SURFACE_2 to { c, _ -> c.surfaceContainer },
    Ink.SURFACE_3 to { c, _ -> c.surfaceContainerHighest },
    Ink.PRIMARY to { c, _ -> c.primary },
    Ink.PRIMARY_SOFT to { c, _ -> c.primaryContainer },
    Ink.ON_PRIMARY to { c, _ -> c.onPrimary },
    Ink.ON_PRIMARY_SOFT to { c, _ -> c.onPrimaryContainer },
    Ink.ACCENT to { c, _ -> c.tertiary },
    Ink.ACCENT_SOFT to { c, _ -> c.tertiaryContainer },
    Ink.TEXT to { c, _ -> c.onSurfaceVariant },
    Ink.OK to { _, isDark -> Color(0xFF7FD3A0.takeIf { isDark } ?: 0xFF2F7D4F) },
    Ink.TERMINAL to { _, _ -> Color(0xFF23202B) },
    Ink.TERMINAL_TEXT to { _, _ -> Color(0xFF9EF0B8) },
)

/** How a shape is painted: its color and a fill or a round-capped stroke. */
class ArtPaint(val color: Color, val style: DrawStyle)

/** The drawing calls of an illustration, in the box's units (SVG-like: y grows down, text sits on its baseline). */
class ArtScope(
    private val canvas: DrawScope,
    private val scheme: ColorScheme,
    private val isDark: Boolean,
    private val measurer: TextMeasurer,
    private val labels: Map<String, String>,
    private val capybara: Painter,
) {
    private var alpha = 1f

    fun fill(ink: Ink) = ArtPaint(INKS.getValue(ink)(scheme, isDark), Fill)
    fun fill(argb: Long) = ArtPaint(Color(argb), Fill)
    fun stroke(ink: Ink, width: Float, dash: FloatArray? = null) = stroke(INKS.getValue(ink)(scheme, isDark), width, dash)
    fun stroke(argb: Long, width: Float, dash: FloatArray? = null) = stroke(Color(argb), width, dash)
    private fun stroke(color: Color, width: Float, dash: FloatArray?) =
        ArtPaint(color, Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash?.let { PathEffect.dashPathEffect(it) }))

    fun label(key: String): String = labels.getValue(key)

    fun circle(cx: Float, cy: Float, r: Float, paint: ArtPaint, alpha: Float = 1f) =
        canvas.drawCircle(paint.color, r, Offset(cx, cy), this.alpha * alpha, paint.style)

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, paint: ArtPaint, alpha: Float = 1f) =
        canvas.drawOval(paint.color, Offset(cx - rx, cy - ry), Size(rx * 2, ry * 2), this.alpha * alpha, paint.style)

    fun rect(x: Float, y: Float, w: Float, h: Float, r: Float, paint: ArtPaint, alpha: Float = 1f) =
        canvas.drawRoundRect(paint.color, Offset(x, y), Size(w, h), CornerRadius(r.coerceAtMost(minOf(w, h) / 2)), paint.style, this.alpha * alpha)

    fun path(d: String, paint: ArtPaint, alpha: Float = 1f) =
        canvas.drawPath(PathParser().parsePathString(d).toPath(), paint.color, this.alpha * alpha, paint.style)

    fun text(text: String, x: Float, y: Float, size: Float, paint: ArtPaint, weight: Int = 400, centered: Boolean = false, alpha: Float = 1f) {
        val style = TextStyle(color = paint.color, fontSize = (size / canvas.density / canvas.fontScale).sp, fontWeight = FontWeight(weight))
        val layout = measurer.measure(text, style)
        val left = x - layout.size.width * (0.5f.takeIf { centered } ?: 0f)
        canvas.drawText(layout, topLeft = Offset(left, y - layout.firstBaseline), alpha = this.alpha * alpha)
    }

    /** The installer's capybara, as a square of [size] from ([x], [y]). */
    fun capybara(x: Float, y: Float, size: Float) {
        canvas.translate(x, y) { with(capybara) { draw(Size(size, size), alpha = this@ArtScope.alpha) } }
    }

    /** Children drawn moved, turned or scaled, and faded by [alpha]. */
    fun group(alpha: Float = 1f, transform: ArtTransform.() -> Unit = {}, block: ArtScope.() -> Unit) {
        val outer = this.alpha
        this.alpha = outer * alpha
        canvas.withTransform({ ArtTransform(this).transform() }) { this@ArtScope.block() }
        this.alpha = outer
    }
}

/** SVG transforms: rotations and scales turn around the origin unless a center is given. */
class ArtTransform(private val transform: DrawTransform) {
    fun translate(x: Float, y: Float) = transform.translate(x, y)
    fun rotate(degrees: Float) = transform.rotate(degrees, Offset.Zero)
    fun rotate(degrees: Float, cx: Float, cy: Float) = transform.rotate(degrees, Offset(cx, cy))
    fun scale(factor: Float) = transform.scale(factor, factor, Offset.Zero)
}

/** The illustration of each page. */
enum class Art(val draw: ArtScope.() -> Unit) {
    WELCOME(WELCOME_ART), LIVE(LIVE_ART), GOOGLE(GOOGLE_ART), CERT(CERT_ART), LINUX(LINUX_ART),
    INSTALL(INSTALL_ART), UPDATES(UPDATES_ART), PC(PC_ART), HELP(HELP_ART), READY(READY_ART),
}

/** Draws [art] as large as it fits, centered. */
@Composable
fun TourArt(art: Art, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val isDark = isSystemInDarkTheme()
    val measurer = rememberTextMeasurer()
    val capybara = painterResource(R.drawable.capybara_installer)
    val labels = mapOf("disk1" to stringResource(R.string.tour_art_disk, 1), "disk2" to stringResource(R.string.tour_art_disk, 2))
    Canvas(modifier) {
        val scale = minOf(size.width / ART_WIDTH, size.height / ART_HEIGHT)
        translate((size.width - ART_WIDTH * scale) / 2, (size.height - ART_HEIGHT * scale) / 2) {
            withTransform({ scale(scale, scale, Offset.Zero) }) {
                ArtScope(this, scheme, isDark, measurer, labels, capybara).apply(art.draw)
            }
        }
    }
}

private val WELCOME_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    capybara(42f, 14f, 316f)
}

private val READY_ART: ArtScope.() -> Unit = {
    circle(200f, 170f, 150f, fill(Ink.BACKDROP))
    capybara(62f, 64f, 270f)
    circle(318f, 92f, 36f, fill(Ink.OK))
    path("M302 92l11 11 22-22", stroke(0xFFFFFFFF, 7f))
    group(alpha = 0.85f) {
        circle(76f, 92f, 7f, fill(Ink.ACCENT))
        circle(104f, 56f, 5f, fill(Ink.PRIMARY))
        circle(250f, 44f, 6f, fill(Ink.ACCENT))
        circle(352f, 178f, 5f, fill(Ink.PRIMARY))
    }
}

private val LIVE_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    path("M110 120a110 110 0 0 1 180 0", stroke(Ink.ACCENT, 4f, dash = floatArrayOf(2f, 14f)))
    path("M290 230a110 110 0 0 1-180 0", stroke(Ink.ACCENT, 4f, dash = floatArrayOf(2f, 14f)))
    path("M282 104l10 18-20 2", stroke(Ink.ACCENT, 4f))
    path("M118 246l-10-18 20-2", stroke(Ink.ACCENT, 4f))
    rect(172f, 70f, 56f, 44f, 6f, fill(Ink.SURFACE_3))
    rect(184f, 82f, 10f, 10f, 2f, fill(Ink.SURFACE))
    rect(206f, 82f, 10f, 10f, 2f, fill(Ink.SURFACE))
    rect(150f, 110f, 100f, 170f, 22f, fill(Ink.PRIMARY))
    rect(168f, 140f, 64f, 12f, 6f, fill(Ink.PRIMARY_SOFT))
    rect(168f, 162f, 44f, 12f, 6f, fill(Ink.PRIMARY_SOFT), alpha = 0.7f)
    circle(200f, 246f, 12f, fill(Ink.ACCENT))
    group(transform = { translate(262f, 170f) }) {
        rect(0f, 0f, 74f, 60f, 12f, fill(Ink.SURFACE))
        path("M18 30h38M37 12v36", stroke(Ink.TEXT, 3f), alpha = 0.35f)
        text("RAM", 37f, 38f, 22f, fill(Ink.TEXT), weight = 700, centered = true)
    }
    group(transform = { translate(62f, 170f) }) {
        rect(0f, 0f, 74f, 60f, 12f, fill(Ink.SURFACE))
        path("M22 22l30 18M52 22 22 40", stroke(Ink.ACCENT, 4f))
    }
}

private val GOOGLE_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    rect(70f, 80f, 230f, 190f, 20f, fill(Ink.SURFACE))
    rect(70f, 80f, 230f, 36f, 20f, fill(Ink.SURFACE_2))
    rect(70f, 100f, 230f, 16f, 0f, fill(Ink.SURFACE_2))
    circle(92f, 98f, 5f, fill(Ink.SURFACE_3))
    circle(108f, 98f, 5f, fill(Ink.SURFACE_3))
    rect(94f, 136f, 44f, 44f, 12f, fill(Ink.SURFACE_3))
    rect(152f, 136f, 44f, 44f, 12f, fill(Ink.SURFACE_3))
    rect(210f, 136f, 44f, 44f, 12f, fill(Ink.SURFACE_3))
    rect(94f, 196f, 44f, 44f, 12f, fill(Ink.SURFACE_3))
    rect(152f, 196f, 44f, 44f, 12f, fill(Ink.SURFACE_3))
    rect(210f, 196f, 44f, 44f, 12f, stroke(Ink.ACCENT, 3f, dash = floatArrayOf(6f, 6f)))
    group(transform = { translate(262f, 186f); rotate(12f) }) {
        path("M28 0a12 12 0 1 1 24 0v12h24v24H64a12 12 0 1 0 0 24h12v24H52V72a12 12 0 1 0-24 0v12H4V60h12a12 12 0 1 0 0-24H4V12h24z", fill(Ink.ACCENT))
        path("M40 30v28M26 44h28", stroke(0xFFFFFFFF, 6f))
    }
    path("M250 216c-6-14-6-26 0-36", stroke(Ink.ACCENT, 4f), alpha = 0.6f)
}

private val LINUX_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    rect(46f, 78f, 210f, 150f, 16f, fill(Ink.TERMINAL))
    circle(66f, 96f, 5f, fill(0xFF3A3644))
    circle(82f, 96f, 5f, fill(0xFF3A3644))
    path("M66 126l14 10-14 10", stroke(Ink.TERMINAL_TEXT, 4f))
    rect(90f, 142f, 96f, 6f, 3f, fill(Ink.TERMINAL_TEXT))
    rect(66f, 162f, 140f, 6f, 3f, fill(0xFF6F6A7A))
    rect(66f, 178f, 110f, 6f, 3f, fill(0xFF6F6A7A))
    rect(66f, 198f, 14f, 10f, 2f, fill(Ink.TERMINAL_TEXT))
    rect(176f, 150f, 190f, 136f, 16f, fill(Ink.SURFACE))
    rect(176f, 150f, 190f, 30f, 16f, fill(Ink.SURFACE_2))
    rect(176f, 166f, 190f, 14f, 0f, fill(Ink.SURFACE_2))
    rect(192f, 160f, 60f, 8f, 4f, fill(Ink.SURFACE_3))
    circle(350f, 164f, 5f, fill(Ink.SURFACE_3))
    rect(192f, 194f, 62f, 76f, 8f, fill(Ink.PRIMARY_SOFT))
    rect(264f, 194f, 86f, 12f, 6f, fill(Ink.SURFACE_3))
    rect(264f, 214f, 70f, 12f, 6f, fill(Ink.SURFACE_3))
    rect(264f, 234f, 80f, 12f, 6f, fill(Ink.SURFACE_3))
    circle(223f, 222f, 14f, fill(Ink.ACCENT))
    path("M216 222l5 5 9-9", stroke(0xFFFFFFFF, 3.5f))
    group(transform = { translate(92f, 262f) }) {
        rect(0f, 0f, 38f, 38f, 11f, fill(Ink.PRIMARY))
        rect(48f, 0f, 38f, 38f, 11f, fill(Ink.ACCENT))
        rect(96f, 0f, 38f, 38f, 11f, fill(Ink.SURFACE_3))
    }
}

private val INSTALL_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    text(label("disk1"), 62f, 92f, 15f, fill(Ink.TEXT), weight = 600)
    rect(60f, 102f, 280f, 56f, 12f, fill(Ink.SURFACE))
    rect(66f, 108f, 34f, 44f, 8f, fill(Ink.SURFACE_3))
    rect(104f, 108f, 230f, 44f, 8f, fill(Ink.PRIMARY_SOFT))
    text("Windows", 118f, 135f, 14f, fill(Ink.ON_PRIMARY_SOFT), weight = 600)
    group(transform = { translate(250f, 116f) }) {
        path("M0 6a4 4 0 0 1 4-4h12l5 5h25a4 4 0 0 1 4 4v14a4 4 0 0 1-4 4H4a4 4 0 0 1-4-4z", fill(Ink.ACCENT))
        text("lineage", 25f, 22f, 10f, fill(0xFFFFFFFF), weight = 700, centered = true)
    }
    text(label("disk2"), 62f, 200f, 15f, fill(Ink.TEXT), weight = 600)
    rect(60f, 210f, 280f, 56f, 12f, fill(Ink.SURFACE))
    rect(66f, 216f, 150f, 44f, 8f, fill(Ink.SURFACE_3))
    rect(220f, 216f, 114f, 44f, 8f, stroke(Ink.ACCENT, 3f, dash = floatArrayOf(7f, 6f)))
    path("M277 228v20M267 238h20", stroke(Ink.ACCENT, 4f))
    group(transform = { translate(130f, 282f) }) {
        rect(0f, 0f, 140f, 58f, 12f, fill(Ink.TERMINAL))
        rect(8f, 9f, 124f, 18f, 5f, fill(0xFF3D3550))
        text("LineageOS", 18f, 22f, 11f, fill(0xFFE8DEFD), weight = 700)
        text("Windows", 18f, 45f, 11f, fill(0xFF9D96AA))
    }
    path("M200 160v18M200 268v10", stroke(Ink.TEXT, 3f, dash = floatArrayOf(3f, 6f)))
}

private val UPDATES_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    group(transform = { translate(-14f, 14f) }) {
        rect(106f, 120f, 190f, 150f, 18f, fill(Ink.SURFACE_3))
    }
    rect(106f, 120f, 190f, 150f, 18f, fill(Ink.SURFACE))
    circle(201f, 180f, 38f, fill(Ink.PRIMARY_SOFT))
    path("M201 160v36M186 182l15 15 15-15", stroke(Ink.PRIMARY, 7f))
    rect(140f, 236f, 122f, 10f, 5f, fill(Ink.SURFACE_2))
    rect(140f, 236f, 84f, 10f, 5f, fill(Ink.PRIMARY))
    group(transform = { translate(276f, 72f) }) {
        circle(34f, 34f, 34f, fill(Ink.ACCENT))
        path("M20 34a14 14 0 1 0 4-10", stroke(0xFFFFFFFF, 5f))
        path("M20 16v10h10", stroke(0xFFFFFFFF, 5f))
    }
    group(transform = { translate(70f, 70f) }) {
        rect(0f, 0f, 76f, 34f, 17f, fill(Ink.ACCENT_SOFT))
        rect(12f, 12f, 52f, 10f, 5f, fill(Ink.ACCENT))
    }
}

private val PC_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    rect(56f, 190f, 220f, 96f, 16f, fill(Ink.SURFACE))
    rect(70f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(98f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(126f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(154f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(182f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(210f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(238f, 204f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(80f, 230f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(108f, 230f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(136f, 230f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(164f, 230f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(192f, 230f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(220f, 230f, 22f, 20f, 5f, fill(Ink.SURFACE_3))
    rect(104f, 256f, 120f, 18f, 5f, fill(Ink.SURFACE_3))
    rect(108f, 204f, 22f, 20f, 5f, fill(Ink.PRIMARY))
    rect(80f, 230f, 22f, 20f, 5f, fill(Ink.PRIMARY))
    rect(108f, 230f, 22f, 20f, 5f, fill(Ink.PRIMARY))
    rect(136f, 230f, 22f, 20f, 5f, fill(Ink.PRIMARY))
    text("W", 119f, 219f, 11f, fill(Ink.ON_PRIMARY), weight = 700, centered = true)
    text("A", 91f, 245f, 11f, fill(Ink.ON_PRIMARY), weight = 700, centered = true)
    text("S", 119f, 245f, 11f, fill(Ink.ON_PRIMARY), weight = 700, centered = true)
    text("D", 147f, 245f, 11f, fill(Ink.ON_PRIMARY), weight = 700, centered = true)
    rect(292f, 196f, 54f, 84f, 27f, fill(Ink.SURFACE))
    path("M319 198v30", stroke(Ink.TEXT, 3f))
    rect(314f, 210f, 10f, 16f, 5f, fill(Ink.ACCENT))
    group(transform = { translate(110f, 66f) }) {
        path("M40 20h100a40 40 0 0 1 37 55l-6 14a20 20 0 0 1-34 4l-14-17H57L43 93a20 20 0 0 1-34-4l-6-14A40 40 0 0 1 40 20z", fill(Ink.PRIMARY))
        path("M44 46v24M32 58h24", stroke(Ink.ON_PRIMARY, 7f))
        circle(132f, 50f, 7f, fill(Ink.ACCENT))
        circle(148f, 64f, 7f, fill(Ink.ACCENT_SOFT))
    }
}

private val HELP_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    rect(80f, 70f, 170f, 214f, 18f, fill(Ink.SURFACE))
    rect(100f, 96f, 90f, 12f, 6f, fill(Ink.PRIMARY))
    rect(100f, 126f, 130f, 9f, 4.5f, fill(Ink.SURFACE_3))
    rect(100f, 148f, 110f, 9f, 4.5f, fill(Ink.SURFACE_3))
    rect(100f, 170f, 124f, 9f, 4.5f, fill(Ink.SURFACE_3))
    rect(100f, 192f, 96f, 9f, 4.5f, fill(Ink.SURFACE_3))
    rect(100f, 214f, 118f, 9f, 4.5f, fill(Ink.SURFACE_3))
    rect(100f, 236f, 84f, 9f, 4.5f, fill(Ink.SURFACE_3))
    group(transform = { translate(206f, 168f) }) {
        path("M14 0h56l26 26v80a14 14 0 0 1-14 14H14A14 14 0 0 1 0 106V14A14 14 0 0 1 14 0z", fill(Ink.ACCENT))
        path("M70 0v26h26", fill(0xFFFFFFFF), alpha = 0.35f)
        rect(30f, 16f, 10f, 8f, 2f, fill(0xFFFFFFFF))
        rect(40f, 28f, 10f, 8f, 2f, fill(0xFFFFFFFF))
        rect(30f, 40f, 10f, 8f, 2f, fill(0xFFFFFFFF))
        rect(40f, 52f, 10f, 8f, 2f, fill(0xFFFFFFFF))
        rect(28f, 66f, 24f, 22f, 5f, fill(0xFFFFFFFF))
    }
    group(transform = { translate(300f, 86f) }) {
        circle(28f, 28f, 28f, fill(Ink.PRIMARY_SOFT))
        path("M28 14v18", stroke(Ink.PRIMARY, 6f))
        circle(28f, 42f, 3.6f, fill(Ink.PRIMARY))
    }
}

private val CERT_ART: ArtScope.() -> Unit = {
    circle(200f, 175f, 150f, fill(Ink.BACKDROP))
    rect(62f, 104f, 214f, 140f, 18f, fill(Ink.SURFACE))
    rect(62f, 104f, 214f, 34f, 18f, fill(Ink.SURFACE_2))
    rect(62f, 122f, 214f, 16f, 0f, fill(Ink.SURFACE_2))
    rect(80f, 116f, 58f, 10f, 5f, fill(Ink.SURFACE_3))
    circle(108f, 182f, 24f, fill(Ink.PRIMARY_SOFT))
    circle(108f, 176f, 9f, fill(Ink.PRIMARY))
    path("M92 198a16 12 0 0 1 32 0", fill(Ink.PRIMARY))
    rect(146f, 166f, 104f, 10f, 5f, fill(Ink.SURFACE_3))
    rect(146f, 186f, 76f, 10f, 5f, fill(Ink.SURFACE_3))
    rect(80f, 216f, 170f, 14f, 7f, fill(Ink.ACCENT_SOFT))
    rect(88f, 220f, 120f, 6f, 3f, fill(Ink.ACCENT))
    group(transform = { translate(240f, 160f) }) {
        path("M48 0 8 16v34c0 30 18 52 40 62 22-10 40-32 40-62V16z", fill(Ink.PRIMARY))
        path("M30 56l13 13 24-26", stroke(0xFFFFFFFF, 7f))
    }
    group(alpha = 0.85f) {
        circle(300f, 96f, 7f, fill(Ink.ACCENT))
        circle(86f, 80f, 5f, fill(Ink.PRIMARY))
    }
}
