package jp.nico2525.sukashimap.model

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.res.ResourcesCompat
import jp.nico2525.sukashimap.R
import jp.nico2525.sukashimap.attempt
import kotlinx.serialization.Serializable

private const val WHITE = 0xFFFFFFFF.toInt()

/** How a font is sourced; system Japanese faces have no bundled resource. */
sealed interface FontSource {
    data class Bundled(val resId: Int) : FontSource
    data class System(val family: String) : FontSource
}

@Serializable
enum class OverlayFont(val displayName: String, val source: FontSource, val coversCjk: Boolean = false) {
    DEFAULT("Default", FontSource.System("sans-serif"), coversCjk = true),
    BARLOW("Barlow", FontSource.Bundled(R.font.barlow_bold)),
    JETBRAINS_MONO("JetBrains Mono", FontSource.Bundled(R.font.jetbrains_mono_bold)),
    DM_SANS("DM Sans", FontSource.Bundled(R.font.dm_sans_bold)),
    OUTFIT("Outfit", FontSource.Bundled(R.font.outfit_bold)),
    ARTEMIS_INTER("ARTEMIS INTER", FontSource.Bundled(R.font.artemis_inter)),
    KAISEI_TOKUMIN("Kaisei Tokumin", FontSource.Bundled(R.font.kaisei_tokumin_bold), coversCjk = true),
    JP_SANS("Noto Sans JP（システム）", FontSource.System("sans-serif"), coversCjk = true),
    JP_SERIF("Noto Serif JP（システム）", FontSource.System("serif"), coversCjk = true);

    fun typeface(context: Context): Typeface = when (val s = source) {
        is FontSource.System -> Typeface.create(s.family, Typeface.BOLD)
        is FontSource.Bundled -> attempt("Font $displayName is missing") { ResourcesCompat.getFont(context, s.resId) }.getOrNull()
            ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    val composeFamily: FontFamily
        get() = when (source) {
            is FontSource.System -> if (source.family == "serif") FontFamily.Serif else FontFamily.SansSerif
            is FontSource.Bundled -> FontFamily(Font(source.resId, FontWeight.Bold))
        }
}

val COLOR_SWATCHES: List<Int> = listOf(
    0xFFFFFFFF, 0xFF1A1A1A, 0xFF767676, 0xFF0078D7, 0xFF002050, 0xFFFFB900, 0xFFD83B01, 0xFF008272, 0xFF107C10,
).map { it.toInt() }

@Serializable
enum class Corner(val label: String, val isRight: Boolean, val isBottom: Boolean) {
    TOP_LEFT("左上", false, false),
    TOP_RIGHT("右上", true, false),
    BOTTOM_LEFT("左下", false, true),
    BOTTOM_RIGHT("右下", true, true),
}

@Serializable
enum class TextRole(val label: String) { TITLE("タイトル"), SUBTITLE("サブタイトル"), LOCATION("座標・地名"), DATE("日付") }

enum class Target(val label: String) { TEXT("テキスト"), MAP("地図") }

@Serializable
data class NormOffset(val x: Float, val y: Float)

/** Where a draggable overlay sits: snapped to [corner] unless moved to [free] (centre, fraction of canvas). */
@Serializable
data class Placement(val corner: Corner, val free: NormOffset? = null, val scale: Float = 1f)

const val MIN_SCALE = 0.5f
const val MAX_SCALE = 2.5f
const val MIN_ZOOM = 0.5f
const val MAX_ZOOM = 5f

@Serializable
data class OverlayStyle(
    val font: OverlayFont = OverlayFont.OUTFIT,
    val textColor: Int = WHITE,
    val routeColor: Int = WHITE,
    val borderColor: Int = WHITE,
    val showMap: Boolean = true,
    val text: Placement = Placement(Corner.BOTTOM_RIGHT),
    val map: Placement = Placement(Corner.BOTTOM_LEFT),
    /** Per-role text multipliers; a missing role means 1. */
    val sizes: Map<TextRole, Float> = emptyMap(),
    val zoom: Float = 1f,
    val pan: NormOffset = NormOffset(0f, 0f),
) {
    fun size(role: TextRole): Float = (sizes[role] ?: 1f).coerceIn(MIN_SCALE, MAX_SCALE)

    fun placement(target: Target): Placement = when (target) {
        Target.TEXT -> text
        Target.MAP -> map
    }

    fun with(target: Target, placement: Placement): OverlayStyle = when (target) {
        Target.TEXT -> copy(text = placement)
        Target.MAP -> copy(map = placement)
    }

    fun withLayoutReset(): OverlayStyle = copy(
        text = Placement(text.corner),
        map = Placement(map.corner),
        sizes = emptyMap(),
        zoom = 1f,
        pan = NormOffset(0f, 0f),
    )

    val hasCustomLayout: Boolean get() = this != withLayoutReset()
}

@Serializable
data class StylePreset(val id: String, val name: String, val style: OverlayStyle) {
    val isCustom: Boolean get() = id.startsWith("custom_")
}

@Serializable
enum class CropAspectPreset(val label: String, val landscapeLabel: String, val portraitRatio: Float?) {
    ORIGINAL("オリジナル", "オリジナル", null),
    FREE("フリー", "フリー", null),
    RATIO_1_1("1:1", "1:1", 1f),
    RATIO_4_5("4:5", "5:4", 4f / 5f),
    RATIO_9_16("9:16", "16:9", 9f / 16f),
    RATIO_2_3("2:3", "3:2", 2f / 3f),
}

data class CropFrameSettings(
    val aspectPreset: CropAspectPreset = CropAspectPreset.ORIGINAL,
    val isLandscapeOrientation: Boolean = false,
    val freeAspectRatio: Float = 1f,
    val cropCenterX: Float = 0.5f,
    val cropCenterY: Float = 0.5f,
    val cropZoom: Float = 1f,
    val frameMarginRatio: Float = 0f,
    val frameColorArgb: Int = WHITE,
) {
    val margin: Float get() = frameMarginRatio.coerceIn(0f, MAX_MARGIN).takeIf { it > 0.001f } ?: 0f

    fun effectiveAspect(sourceWidth: Int, sourceHeight: Int): Float {
        if (aspectPreset == CropAspectPreset.FREE) return freeAspectRatio.coerceIn(0.4f, 2.5f)
        val base = aspectPreset.portraitRatio ?: return sourceWidth.toFloat() / sourceHeight.coerceAtLeast(1)
        return if (isLandscapeOrientation && base != 1f) 1f / base else base
    }

    companion object {
        const val MAX_MARGIN = 0.49f
    }
}

@Serializable
enum class ExportFormat(val label: String, val extension: String, val mimeType: String) {
    JPEG_95("JPEG (高画質 95%)", "jpg", "image/jpeg"),
    PNG_LOSSLESS("PNG (ロスレス無劣化)", "png", "image/png"),
}

@Serializable
enum class ThemeMode(val label: String) { SYSTEM("システム"), LIGHT("ライト"), DARK("ダーク") }

@Serializable
data class Settings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val autoLocation: Boolean = true,
    val preserveHdr: Boolean = true,
    val exportFormat: ExportFormat = ExportFormat.JPEG_95,
)
