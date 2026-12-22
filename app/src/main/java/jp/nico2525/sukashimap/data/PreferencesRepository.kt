package jp.nico2525.sukashimap.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import jp.nico2525.sukashimap.attempt
import jp.nico2525.sukashimap.model.Corner
import jp.nico2525.sukashimap.model.ExportFormat
import jp.nico2525.sukashimap.model.Leg
import jp.nico2525.sukashimap.model.NormOffset
import jp.nico2525.sukashimap.model.OverlayFont
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Placement
import jp.nico2525.sukashimap.model.Settings
import jp.nico2525.sukashimap.model.StylePreset
import jp.nico2525.sukashimap.model.TextRole
import jp.nico2525.sukashimap.model.ThemeMode
import jp.nico2525.sukashimap.model.mode
import jp.nico2525.sukashimap.model.summary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val Context.store by preferencesDataStore(name = "sukashi_map_prefs")

data class UserPrefs(
    val settings: Settings = Settings(),
    val style: OverlayStyle = OverlayStyle(),
    val presets: List<StylePreset> = DEFAULT_PRESETS,
    val history: List<Leg> = emptyList(),
)

private const val WHITE = 0xFFFFFFFF.toInt()

val DEFAULT_PRESETS: List<StylePreset> = listOf(
    StylePreset("classic_sukashi", "Sukashi Classic (Outfit)", OverlayStyle()),
    StylePreset(
        "rail_amber", "Shinkansen Amber (Barlow)",
        OverlayStyle(OverlayFont.BARLOW, routeColor = 0xFFFFB900.toInt(), text = Placement(Corner.TOP_LEFT), map = Placement(Corner.TOP_RIGHT)),
    ),
    StylePreset(
        "kaisei_mincho", "Kaisei 旅情明朝",
        OverlayStyle(OverlayFont.KAISEI_TOKUMIN, routeColor = 0xFFD83B01.toInt(), text = Placement(Corner.BOTTOM_LEFT), map = Placement(Corner.TOP_RIGHT)),
    ),
    StylePreset(
        "white_frame_ink", "White Frame Ink",
        OverlayStyle(OverlayFont.DM_SANS, 0xFF1A1A1A.toInt(), 0xFF0078D7.toInt(), 0xFF1A1A1A.toInt()),
    ),
)

/** The pre-v0.4 flat style; decoded once and migrated to [OverlayStyle] placements. */
@Serializable
private data class LegacyStyle(
    val font: OverlayFont = OverlayFont.OUTFIT,
    val textColorArgb: Int = WHITE,
    val routeColorArgb: Int = WHITE,
    val borderColorArgb: Int = WHITE,
    val showMap: Boolean = true,
    val textCorner: Corner = Corner.BOTTOM_RIGHT,
    val mapCorner: Corner = Corner.BOTTOM_LEFT,
    val textFreePos: NormOffset? = null,
    val mapFreePos: NormOffset? = null,
    val textScale: Float = 1f,
    val titleScale: Float = 1f,
    val subtitleScale: Float = 1f,
    val locationScale: Float = 1f,
    val dateScale: Float = 1f,
    val mapBoxScale: Float = 1f,
    val mapInternalZoom: Float = 1f,
    val mapInternalPanX: Float = 0f,
    val mapInternalPanY: Float = 0f,
) {
    fun migrate() = OverlayStyle(
        font, textColorArgb, routeColorArgb, borderColorArgb, showMap,
        text = Placement(textCorner, textFreePos, textScale),
        map = Placement(mapCorner, mapFreePos, mapBoxScale),
        sizes = mapOf(
            TextRole.TITLE to titleScale, TextRole.SUBTITLE to subtitleScale,
            TextRole.LOCATION to locationScale, TextRole.DATE to dateScale,
        ).filterValues { it != 1f },
        zoom = mapInternalZoom,
        pan = NormOffset(mapInternalPanX, mapInternalPanY),
    )
}

/** JSON for persisted state; a style without a `text` placement is the legacy flat schema. Decoding throws on malformed input. */
internal object StyleCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun style(element: JsonElement): OverlayStyle =
        if (element is JsonObject && "text" !in element) {
            json.decodeFromJsonElement(LegacyStyle.serializer(), element).migrate()
        } else {
            json.decodeFromJsonElement(OverlayStyle.serializer(), element)
        }

    fun decodeSettings(text: String): Settings = json.decodeFromString(Settings.serializer(), text)

    fun decodeStyle(text: String): OverlayStyle = style(json.parseToJsonElement(text))

    fun decodePresets(text: String): List<StylePreset> = json.parseToJsonElement(text).jsonArray.map { element ->
        val obj = element.jsonObject
        StylePreset(obj.getValue("id").jsonPrimitive.content, obj.getValue("name").jsonPrimitive.content, style(obj.getValue("style")))
    }

    fun encodePresets(presets: List<StylePreset>) = json.encodeToString(ListSerializer(StylePreset.serializer()), presets)

    fun decodeHistory(text: String): List<Leg> = json.decodeFromString(ListSerializer(Leg.serializer()), text)

    fun encodeHistory(history: List<Leg>) = json.encodeToString(ListSerializer(Leg.serializer()), history)

    /** Newest first, one entry per summary, at most five per mode. */
    fun withEntry(history: List<Leg>, leg: Leg): List<Leg> =
        (listOf(leg) + history.filterNot { it.mode == leg.mode && it.summary == leg.summary })
            .groupBy { it.mode }.values.flatMap { it.take(5) }
}

private val SETTINGS = stringPreferencesKey("settings_v2")
private val STYLE = stringPreferencesKey("saved_overlay_style")
private val PRESETS = stringPreferencesKey("saved_style_presets")
private val HISTORY = stringPreferencesKey("history_v2")

private val DECODERS: Map<Preferences.Key<String>, (String) -> Any> = mapOf(
    SETTINGS to StyleCodec::decodeSettings,
    STYLE to StyleCodec::decodeStyle,
    PRESETS to StyleCodec::decodePresets,
    HISTORY to StyleCodec::decodeHistory,
)

/** Unreadable values fall back to defaults, and the next write would erase them for good; keep the original text. */
internal fun MutablePreferences.keepUnreadable() = DECODERS.forEach { (key, decode) ->
    val raw = this[key] ?: return@forEach
    if (runCatching { decode(raw) }.isFailure) this[stringPreferencesKey("${key.name}_unreadable")] = raw
}

class PreferencesRepository(context: Context) {
    private val store = context.store

    private companion object {
        /** Pre-v0.4 keys: settings are migrated, the flat TransportInfo history is dropped. */
        val LEGACY_HISTORY = stringPreferencesKey("recent_transport_history")
        val LEGACY_THEME = stringPreferencesKey("theme_mode")
        val LEGACY_DYNAMIC = booleanPreferencesKey("dynamic_color")
        val LEGACY_LOCATION = booleanPreferencesKey("auto_location")
        val LEGACY_HDR = booleanPreferencesKey("preserve_ultra_hdr")
        val LEGACY_FORMAT = stringPreferencesKey("default_export_format")
    }

    private fun <T> Preferences.read(key: Preferences.Key<String>, decode: (String) -> T): T? =
        this[key]?.let { raw -> attempt("Saved ${key.name} is unreadable") { decode(raw) }.getOrNull() }

    private fun Preferences.settings(): Settings =
        read(SETTINGS, StyleCodec::decodeSettings) ?: Settings(
            themeMode = ThemeMode.entries.firstOrNull { it.name == this[LEGACY_THEME] } ?: ThemeMode.SYSTEM,
            dynamicColor = this[LEGACY_DYNAMIC] ?: true,
            autoLocation = this[LEGACY_LOCATION] ?: true,
            preserveHdr = this[LEGACY_HDR] ?: true,
            exportFormat = ExportFormat.entries.firstOrNull { it.name == this[LEGACY_FORMAT] } ?: ExportFormat.JPEG_95,
        )

    private fun Preferences.presets() = read(PRESETS, StyleCodec::decodePresets)?.ifEmpty { null } ?: DEFAULT_PRESETS

    private fun Preferences.history() = read(HISTORY, StyleCodec::decodeHistory).orEmpty()

    val state: Flow<UserPrefs> = store.data.map { prefs ->
        UserPrefs(prefs.settings(), prefs.read(STYLE, StyleCodec::decodeStyle) ?: OverlayStyle(), prefs.presets(), prefs.history())
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        store.edit {
            it.keepUnreadable()
            block(it)
        }
    }

    suspend fun updateSettings(transform: (Settings) -> Settings) = edit {
        it[SETTINGS] = StyleCodec.json.encodeToString(Settings.serializer(), transform(it.settings()))
    }

    suspend fun saveStyle(style: OverlayStyle) = edit { it[STYLE] = StyleCodec.json.encodeToString(OverlayStyle.serializer(), style) }

    suspend fun recordHistory(leg: Leg) = edit {
        it[HISTORY] = StyleCodec.encodeHistory(StyleCodec.withEntry(it.history(), leg))
        it.remove(LEGACY_HISTORY)
    }

    suspend fun clearHistory() = edit {
        it.remove(HISTORY)
        it.remove(LEGACY_HISTORY)
    }

    suspend fun savePreset(name: String, style: OverlayStyle) = edit {
        val preset = StylePreset("custom_${System.currentTimeMillis()}", name.trim().ifBlank { "My Preset" }, style)
        it[PRESETS] = StyleCodec.encodePresets(it.presets() + preset)
    }

    suspend fun deletePreset(id: String) = edit { prefs ->
        prefs[PRESETS] = StyleCodec.encodePresets(prefs.presets().filterNot { it.id == id })
    }
}
