package jp.nico2525.sukashimap.ui

import android.annotation.SuppressLint
import android.app.Application
import android.graphics.Bitmap
import android.location.LocationManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import jp.nico2525.sukashimap.data.AirlineEntry
import jp.nico2525.sukashimap.data.AirportRepository
import jp.nico2525.sukashimap.data.MapVectorRepository
import jp.nico2525.sukashimap.data.PlaceService
import jp.nico2525.sukashimap.data.PreferencesRepository
import jp.nico2525.sukashimap.data.RailwayRepository
import jp.nico2525.sukashimap.data.UserPrefs
import jp.nico2525.sukashimap.data.tsv
import jp.nico2525.sukashimap.export.MediaIo
import jp.nico2525.sukashimap.export.MediaMeta
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.CropFrameSettings
import jp.nico2525.sukashimap.model.ExportFormat
import jp.nico2525.sukashimap.model.Flight
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Road
import jp.nico2525.sukashimap.model.Settings
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.model.Train
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.render.MapSlice
import jp.nico2525.sukashimap.render.prepareMapSlice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Preview long edge: enough for any phone stage, a quarter of the pixels of a 12 MP original. */
private const val PREVIEW_EDGE = 2048
private const val THUMB_EDGE = 640

sealed interface Media {
    val uri: Uri
    val width: Int
    val height: Int

    /** [preview] is decoded once; [staged] is the preview after crop/frame; [thumb] feeds the crop sheet. */
    data class Photo(override val uri: Uri, val preview: Bitmap, val staged: Bitmap, val thumb: Bitmap) : Media {
        override val width get() = staged.width
        override val height get() = staged.height
    }

    data class Video(override val uri: Uri, override val width: Int, override val height: Int) : Media
}

enum class Busy(val message: String) { LOADING("読み込み中…"), SAVING_IMAGE("画像を保存中…"), SAVING_VIDEO("動画を書き出し中…") }

data class EditorState(
    val media: Media? = null,
    val info: TransportInfo = TransportInfo(),
    val style: OverlayStyle = OverlayStyle(),
    val crop: CropFrameSettings = CropFrameSettings(),
    val slice: MapSlice? = null,
    val routing: Boolean = false,
    val busy: Busy? = null,
)

class SukashiViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    val maps = MapVectorRepository(context)
    val rail = RailwayRepository(context)
    val airports = AirportRepository(context)
    val places = PlaceService(context, maps)
    private val prefs = PreferencesRepository(context)
    val airlines: List<AirlineEntry> by lazy { context.tsv("airlines.tsv").map { AirlineEntry(it[0], it[1], it[2]) } }

    val prefsState: StateFlow<UserPrefs> = prefs.state.stateIn(viewModelScope, SharingStarted.Eagerly, UserPrefs())
    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    // One job per concern: starting a new one cancels the stale one, so no revision counters are needed.
    private var mediaJob: Job? = null
    private var infoJob: Job? = null
    private var geoJob: Job? = null
    private var cropJob: Job? = null
    private var styleJob: Job? = null

    init {
        viewModelScope.launch {
            val saved = prefs.state.first().style
            _state.update { if (it.media == null) it.copy(style = saved) else it }
        }
        viewModelScope.launch {
            maps.preload()
            refreshSlice()
        }
    }

    fun message(text: String) {
        _messages.tryEmit(text)
    }

    /**
     * Shows the photo as soon as a preview-sized bitmap is decoded (EXIF is read in parallel). Map data,
     * routing and reverse geocoding follow in the background and never delay first display.
     */
    fun openMedia(uri: Uri, fromCamera: Boolean = false, onReady: () -> Unit = {}) {
        PerfClock.start()
        listOf(mediaJob, infoJob, geoJob, cropJob).forEach { it?.cancel() }
        mediaJob = viewModelScope.launch {
            _state.update { it.copy(busy = Busy.LOADING) }
            val loaded = load(uri)
            if (loaded == null) {
                _state.update { it.copy(busy = null) }
                message("写真を読み込めませんでした")
                return@launch
            }
            val (media, meta) = loaded
            val coord = meta.coord ?: if (fromCamera && prefsState.value.settings.autoLocation) lastKnownLocation() else null
            val info = _state.value.info.copy(taken = meta.taken ?: LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES))
                .withPhoto(coord, "")
            _state.update { it.copy(media = media, info = info, crop = CropFrameSettings(), busy = null) }
            onReady()
            applyInfo(info, record = false)
            coord?.let(::resolvePlaceName)
        }
    }

    private suspend fun load(uri: Uri): Pair<Media, MediaMeta>? = withContext(Dispatchers.Default) {
        if (MediaIo.isVideo(context, uri)) {
            MediaIo.readVideo(context, uri).let { Media.Video(uri, it.width, it.height) to it.meta }
        } else {
            coroutineScope {
                val meta = async { MediaIo.readPhotoMeta(context, uri) }
                val preview = MediaIo.decode(context, uri, PREVIEW_EDGE) ?: return@coroutineScope null
                Media.Photo(uri, preview, preview, MediaIo.thumbnail(preview, THUMB_EDGE)) to meta.await()
            }
        }
    }

    /** Labels the photo location once the geocoder answers, unless the user picked another place meanwhile. */
    fun resolvePlaceName(coord: Coord) {
        geoJob?.cancel()
        geoJob = viewModelScope.launch {
            val label = places.reverseGeocode(coord)
            _state.update {
                if (it.info.photo.coord != coord) it else it.copy(info = it.info.withPhoto(coord, label.label, label.countryCode))
            }
            refreshSlice()
        }
    }

    /** Commits edited info: map slice first, then the resolved track; optionally records the leg in history. */
    fun applyInfo(info: TransportInfo, record: Boolean = true) {
        _state.update { it.copy(info = info, routing = true) }
        infoJob?.cancel()
        infoJob = viewModelScope.launch {
            refreshSlice()
            val (track, train) = resolveTrack(info)
            _state.update { s -> s.copy(info = s.info.copy(track = track, train = train ?: s.info.train), routing = false) }
            if (record) prefs.recordHistory(_state.value.info.leg)
        }
    }

    private suspend fun refreshSlice() {
        val info = _state.value.info
        val slice = withContext(Dispatchers.Default) { prepareMapSlice(info, maps) }
        _state.update { if (it.info.anchors == info.anchors) it.copy(slice = slice) else it }
    }

    /** The drawn ground track and, for trains, the line detected from the stations. */
    private suspend fun resolveTrack(info: TransportInfo): Pair<List<List<Coord>>, Train?> = when (val leg = info.leg) {
        is Train -> if (leg.from.coord == null || leg.to.coord == null) {
            emptyList<List<Coord>>() to null
        } else {
            val route = rail.route(leg)
            route.track to leg.copy(
                line = leg.line.ifBlank { route.detected?.line.orEmpty() },
                company = leg.company.ifBlank { route.detected?.company.orEmpty() },
            )
        }
        is Road -> {
            val (from, to) = leg.from.coord to leg.to.coord
            (if (from != null && to != null) places.drivingRoute(from, to, info.photo.coord) else emptyList()) to null
        }
        is Flight, is Spot -> emptyList<List<Coord>>() to null
    }

    fun updateStyle(persist: Boolean = true, transform: (OverlayStyle) -> OverlayStyle) {
        val updated = transform(_state.value.style)
        _state.update { it.copy(style = updated) }
        if (!persist) return
        styleJob?.cancel()
        styleJob = viewModelScope.launch {
            delay(180)
            prefs.saveStyle(updated)
        }
    }

    fun resetLayout() {
        updateStyle { it.withLayoutReset() }
        message("透かしの位置とサイズをリセットしました")
    }

    fun applyCrop(settings: CropFrameSettings) {
        _state.update { it.copy(crop = settings) }
        val photo = _state.value.media as? Media.Photo ?: return
        cropJob?.cancel()
        cropJob = viewModelScope.launch {
            val staged = withContext(Dispatchers.Default) { MediaIo.applyCropAndFrame(photo.preview, settings) }
            _state.update { s -> if (s.media == photo) s.copy(media = photo.copy(staged = staged)) else s }
        }
    }

    fun export(format: ExportFormat? = null, share: Boolean = false) {
        val s = _state.value
        val media = s.media ?: return message("写真または動画を選択してください")
        if (s.busy != null) return
        if (s.routing) return message("ルート計算が完了してから保存してください")
        val settings = prefsState.value.settings
        val fmt = format ?: settings.exportFormat
        val video = media is Media.Video
        viewModelScope.launch {
            _state.update { it.copy(busy = if (video) Busy.SAVING_VIDEO else Busy.SAVING_IMAGE) }
            val result = runCatching {
                when (media) {
                    is Media.Photo -> MediaIo.exportPhoto(context, media.uri, s.info, s.style, s.crop, s.slice, fmt, settings.preserveHdr)
                    is Media.Video -> MediaIo.exportVideo(context, media.uri, s.info, s.style, s.crop, s.slice, settings.preserveHdr)
                }
            }
            _state.update { it.copy(busy = null) }
            val saved = result.getOrNull()
            when {
                result.exceptionOrNull() is TimeoutCancellationException -> message("動画の書き出しがタイムアウトしました")
                result.isFailure -> message("書き出しエラー: ${result.exceptionOrNull()?.localizedMessage ?: "不明なエラー"}")
                saved == null -> message("保存に失敗しました")
                else -> {
                    prefs.recordHistory(s.info.leg)
                    message(if (video) "Movies/SukashiMap に保存しました" else "Pictures/SukashiMap に保存しました")
                    if (share) MediaIo.share(context, saved, if (video) "video/mp4" else fmt.mimeType)
                }
            }
        }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        viewModelScope.launch { prefs.updateSettings(transform) }
    }

    fun savePreset(name: String) {
        viewModelScope.launch {
            prefs.savePreset(name, _state.value.style)
            message("プリセット「${name.trim()}」を保存しました")
        }
    }

    fun deletePreset(id: String) {
        viewModelScope.launch { prefs.deletePreset(id) }
    }

    fun clearHistory() {
        viewModelScope.launch {
            prefs.clearHistory()
            message("入力履歴を消去しました")
        }
    }

    /** Last known device position; callers must hold a location permission. */
    @SuppressLint("MissingPermission")
    suspend fun lastKnownLocation(): Coord? = withContext(Dispatchers.IO) {
        runCatching {
            val lm = context.getSystemService(LocationManager::class.java)
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }?.let { Coord(it.longitude, it.latitude) }
        }.getOrNull()
    }
}

/** Photo-open timing written to logcat (tag SukashiPerf) for before/after measurements. */
object PerfClock {
    @Volatile
    private var start = 0L

    fun start() {
        start = android.os.SystemClock.elapsedRealtime()
    }

    fun log(event: String) = android.util.Log.i("SukashiPerf", "$event ${android.os.SystemClock.elapsedRealtime() - start} ms")
}
