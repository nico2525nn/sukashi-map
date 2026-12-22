package jp.nico2525.sukashimap.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.ColorInfo
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import jp.nico2525.sukashimap.attempt
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.CropFrameSettings
import jp.nico2525.sukashimap.model.ExportFormat
import jp.nico2525.sukashimap.model.LocationDisplay
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.render.MapSlice
import jp.nico2525.sukashimap.render.OverlayRenderer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class MediaMeta(val coord: Coord?, val taken: LocalDateTime?)

data class VideoInfo(val width: Int, val height: Int, val meta: MediaMeta)

/** An exported file; [warning] names what had to be left out of it. */
data class Saved(val uri: Uri, val warning: String? = null)

/**
 * The capture location that may be written to exported EXIF: only a real photo coordinate whose label is shown.
 * Departure/arrival coordinates are never substituted — that would leak the wrong place as the camera position.
 */
internal fun exifLocationFor(info: TransportInfo): Coord? = info.photo.coord?.takeIf { info.photo.display != LocationDisplay.NONE }

private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

private fun <T : Any> T?.orFail(message: String): T = this ?: throw IOException(message)

private val VIDEO_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss[.SSS]X")

/** The container's UTC creation time in [zone]; recorders that leave it unset report the 1904 epoch. */
internal fun videoTakenAt(stamp: String, zone: ZoneId): LocalDateTime? =
    attempt("Malformed video time") { ZonedDateTime.parse(stamp, VIDEO_TIME) }.getOrNull()
        ?.takeIf { it.year >= 1990 }?.withZoneSameInstant(zone)?.toLocalDateTime()

/** An encoder that neither advances nor writes for this long is treated as dead; busy devices do pause for half a minute. */
private const val STALL_MS = 120_000L
private const val POLL_MS = 500L

/** Awaits [done]; throws once [position] has not changed for [stallMs]. */
internal suspend fun <T : Any> awaitWhileMoving(done: Deferred<T>, stallMs: Long, pollMs: Long, position: () -> Any): T {
    var last = position()
    var still = 0L
    while (true) {
        withTimeoutOrNull(pollMs) { done.await() }?.let { return it }
        val now = position()
        still = if (now == last) still + pollMs else 0L
        last = now
        if (still >= stallMs) throw IOException("動画の変換が途中で止まりました")
    }
}

/** Names the size actually written when the encoder shrank the video; alignment to its 16 px blocks does not count. */
internal fun shrinkWarning(source: Pair<Int, Int>, written: Pair<Int, Int>): String? {
    val long = max(source.first, source.second) - max(written.first, written.second)
    val short = min(source.first, source.second) - min(written.first, written.second)
    return if (max(long, short) < 16) null else "この端末では元の解像度で書き出せず、${written.first}×${written.second} に縮小しました"
}

object MediaIo {
    fun isVideo(context: Context, uri: Uri): Boolean =
        context.contentResolver.getType(uri).orEmpty().startsWith("video/") || uri.toString().endsWith(".mp4", ignoreCase = true)

    /** Whether [uri] comes from a photo picker that strips the location; only newer ones can be asked to keep it. */
    fun pickerHidesLocation(uri: Uri): Boolean {
        val picked = uri.authority == MediaStore.AUTHORITY && uri.pathSegments.firstOrNull().orEmpty().startsWith("picker")
        return picked && (Build.VERSION.SDK_INT < 33 || SdkExtensions.getExtensionVersion(33) < 23)
    }

    /** The unredacted MediaStore original first, where there is one and it may be read, and [uri] itself last. */
    private fun sources(context: Context, uri: Uri): List<Uri> {
        val media = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
        val original = listOfNotNull(media, uri).mapNotNull { runCatching { MediaStore.setRequireOriginal(it) }.getOrNull() }
        return (original + listOfNotNull(media, uri)).distinct()
    }

    /**
     * Decodes once, already oriented, sampled so the long edge is at most [maxEdge] and the area at most
     * [maxPixels]. JPEG sampling happens inside the decoder, so a 12 MP preview never allocates 12 MP.
     */
    suspend fun decode(context: Context, uri: Uri, maxEdge: Int, maxPixels: Long = 12_000_000L): Bitmap = withContext(Dispatchers.IO) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            var sample = 1
            val (w, h) = info.size.width to info.size.height
            while (max(w, h) / sample > maxEdge || (w.toLong() / sample) * (h / sample) > maxPixels) sample *= 2
            // Power-of-two sampling happens inside the JPEG decoder; an arbitrary target size costs a rescale pass.
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    /** Downscaled copy for thumbnails (crop preview, eyedropper). */
    fun thumbnail(source: Bitmap, maxEdge: Int): Bitmap {
        val scale = maxEdge.toFloat() / max(source.width, source.height)
        if (scale >= 1f) return source
        val (w, h) = (source.width * scale).roundToInt().coerceAtLeast(1) to (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    suspend fun readVideo(context: Context, uri: Uri): VideoInfo = withContext(Dispatchers.IO) {
        MediaMetadataRetriever().use { retriever ->
            val original = sources(context, uri).dropLast(1).any { runCatching { retriever.setDataSource(context, it) }.isSuccess }
            if (!original) retriever.setDataSource(context, uri)
            fun int(key: Int) = retriever.extractMetadata(key)?.toIntOrNull()
            // Never guess the size: the overlay is rendered to match the frame pixel for pixel.
            fun size(key: Int) = int(key)?.takeIf { it > 0 }.orFail("動画の縦横サイズを読み取れませんでした")
            val w = size(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = size(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val rotated = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in setOf(90, 270)
            val iso6709 = Regex("""([+-]\d+\.\d+)([+-]\d+\.\d+)""").find(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION).orEmpty())
            val coord = iso6709?.let { m -> Coord(m.groupValues[2].toDouble(), m.groupValues[1].toDouble()) }
            val taken = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { videoTakenAt(it, ZoneId.systemDefault()) }
            VideoInfo(if (rotated) h else w, if (rotated) w else h, MediaMeta(coord, taken))
        }
    }

    /**
     * Reads GPS and capture time. Photo-picker URIs can redact GPS (Android 13+) or hand out non-seekable streams,
     * so the unredacted MediaStore original and a file descriptor are tried before the plain stream.
     * Null when none of them could be read, as opposed to a photo that simply carries no EXIF.
     */
    suspend fun readPhotoMeta(context: Context, uri: Uri): MediaMeta? = withContext(Dispatchers.IO) {
        val reads = sources(context, uri).asSequence().flatMap { target ->
            sequenceOf(
                { context.contentResolver.openFileDescriptor(target, "r")?.use { ExifInterface(it.fileDescriptor).meta() } },
                { context.contentResolver.openInputStream(target)?.use { ExifInterface(it).meta() } },
            )
        }.mapNotNull { read -> attempt("Reading EXIF failed", read).getOrNull() }
        var merged: MediaMeta? = null
        for (meta in reads) {
            merged = MediaMeta(merged?.coord ?: meta.coord, merged?.taken ?: meta.taken)
            if (merged.coord != null && merged.taken != null) break
        }
        merged
    }

    private fun ExifInterface.meta(): MediaMeta {
        val stamp = getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: getAttribute(ExifInterface.TAG_DATETIME)
        val taken = stamp?.let { attempt("Malformed EXIF time") { LocalDateTime.parse(it.take(19), EXIF_TIME) }.getOrNull() }
        return MediaMeta(latLong?.let { Coord(it[1], it[0]) }, taken)
    }

    internal fun cropRect(srcW: Int, srcH: Int, settings: CropFrameSettings): Rect {
        val aspect = settings.effectiveAspect(srcW, srcH)
        val zoom = settings.cropZoom.coerceIn(1f, 5f)
        val wide = srcW.toFloat() / srcH.coerceAtLeast(1) > aspect
        val cropW = ((if (wide) srcH * aspect else srcW.toFloat()) / zoom).coerceAtLeast(32f)
        val cropH = ((if (wide) srcH.toFloat() else srcW / aspect) / zoom).coerceAtLeast(32f)
        val cx = (settings.cropCenterX.coerceIn(0f, 1f) * srcW).coerceIn(cropW / 2, (srcW - cropW / 2).coerceAtLeast(cropW / 2))
        val cy = (settings.cropCenterY.coerceIn(0f, 1f) * srcH).coerceIn(cropH / 2, (srcH - cropH / 2).coerceAtLeast(cropH / 2))
        return Rect(
            (cx - cropW / 2).roundToInt().coerceAtLeast(0), (cy - cropH / 2).roundToInt().coerceAtLeast(0),
            (cx + cropW / 2).roundToInt().coerceAtMost(srcW), (cy + cropH / 2).roundToInt().coerceAtMost(srcH),
        )
    }

    /** Inner rect of a [w]×[h] canvas left after the matte margin. */
    private fun inner(w: Int, h: Int, margin: Float): RectF {
        val scale = 1f - margin
        return RectF(w * margin / 2, h * margin / 2, w * margin / 2 + w * scale, h * margin / 2 + h * scale)
    }

    fun applyCropAndFrame(source: Bitmap, settings: CropFrameSettings): Bitmap {
        val src = cropRect(source.width, source.height, settings)
        val out = Bitmap.createBitmap(src.width().coerceAtLeast(64), src.height().coerceAtLeast(64), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (settings.margin > 0f) canvas.drawColor(settings.frameColorArgb)
        canvas.drawBitmap(source, src, inner(out.width, out.height, settings.margin), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    /** Everything an export needs besides the source. */
    data class Job(val info: TransportInfo, val style: OverlayStyle, val crop: CropFrameSettings, val slice: MapSlice?, val keepHdr: Boolean)

    suspend fun exportPhoto(context: Context, uri: Uri, job: Job, format: ExportFormat): Saved =
        withContext(Dispatchers.Default) {
            val (info, style, crop, slice, keepHdr) = job
            val source = decode(context, uri, maxEdge = 4600)
            val staged = applyCropAndFrame(source, crop)
            val overlay = Bitmap.createBitmap(staged.width, staged.height, Bitmap.Config.ARGB_8888)
            OverlayRenderer.render(context, Canvas(overlay), staged.width.toFloat(), staged.height.toFloat(), info, style, slice)
            Canvas(staged).drawBitmap(overlay, 0f, 0f, null)
            if (keepHdr && format == ExportFormat.JPEG_95 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                carryGainmap(source, staged, overlay, crop)
            }
            overlay.recycle()
            source.recycle()
            val file = File(File(context.cacheDir, "exports").apply { mkdirs() }, fileName(format.extension))
            try {
                file.outputStream().use {
                    val compress = if (format == ExportFormat.PNG_LOSSLESS) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    if (!staged.compress(compress, 95, it)) throw IOException("画像の圧縮に失敗しました")
                }
                staged.recycle()
                val warning = if (format == ExportFormat.JPEG_95) writeExif(file, info) else null
                Saved(publish(context, file, video = false, format.mimeType, info.taken), warning)
            } finally {
                file.delete()
            }
        }

    /** Crops the Ultra HDR gain map like the photo and neutralises it under the SDR overlay so text stays crisp. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun carryGainmap(source: Bitmap, staged: Bitmap, overlay: Bitmap, crop: CropFrameSettings) {
        val gainmap = source.gainmap ?: return
        val contents = gainmap.gainmapContents
        val src = cropRect(source.width, source.height, crop)
        val (sx, sy) = contents.width.toFloat() / source.width to contents.height.toFloat() / source.height
        val gmSrc = Rect(
            (src.left * sx).roundToInt().coerceIn(0, contents.width - 1), (src.top * sy).roundToInt().coerceIn(0, contents.height - 1),
            (src.right * sx).roundToInt().coerceIn(1, contents.width), (src.bottom * sy).roundToInt().coerceIn(1, contents.height),
        )
        val (w, h) = (staged.width / 4).coerceAtLeast(1) to (staged.height / 4).coerceAtLeast(1)
        val map = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // Black = neutral 1.0× headroom (no boost on the matte); white paint makes ALPHA_8 gain maps write (g, g, g).
        Canvas(map).apply { drawColor(Color.BLACK) }
            .drawBitmap(contents, gmSrc, inner(w, h, crop.margin), Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE })
        val small = Bitmap.createScaledBitmap(overlay, w, h, true)
        val gm = IntArray(w * h).also { map.getPixels(it, 0, w, 0, 0, w, h) }
        val ov = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        for (i in gm.indices) if ((ov[i] ushr 24) > 64) gm[i] = Color.BLACK
        map.setPixels(gm, 0, w, 0, 0, w, h)
        small.recycle()
        gainmap.gainmapContents = map
        staged.gainmap = gainmap
    }

    /** Returns a warning when the photo had to be left without EXIF. */
    private fun writeExif(file: File, info: TransportInfo): String? = attempt("Writing EXIF failed") {
        val exif = ExifInterface(file)
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Sukashi Map")
        info.taken?.withSecond(0)?.format(EXIF_TIME)?.let { stamp ->
            listOf(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_DIGITIZED)
                .forEach { exif.setAttribute(it, stamp) }
        }
        exifLocationFor(info)?.let { exif.setLatLong(it.lat, it.lon) }
        exif.saveAttributes()
    }.fold({ null }, { "撮影日時・位置情報は書き込めませんでした" })

    private fun fileName(extension: String) =
        "SukashiMap_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.$extension"

    /** Copies [file] into Pictures/ or Movies/SukashiMap through a pending MediaStore row. */
    private fun publish(context: Context, file: File, video: Boolean, mime: String, taken: LocalDateTime?): Uri {
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val dir = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            taken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()) }
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/SukashiMap")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val dest = resolver.insert(collection, values).orFail("保存先を作成できませんでした")
        return runCatching {
            val out = resolver.openOutputStream(dest).orFail("保存先を開けませんでした")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
            val published = resolver.update(dest, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if (published <= 0) throw IOException("保存したファイルを公開できませんでした")
            dest
        }.onFailure { resolver.delete(dest, null, null) }.getOrThrow()
    }

    /** Original-resolution MP4 with HDR kept when possible, falling back to an OpenGL tone-map to SDR. */
    suspend fun exportVideo(context: Context, uri: Uri, job: Job, onProgress: (Int) -> Unit): Saved {
        val (info, style, crop, slice, keepHdr) = job
        val video = readVideo(context, uri)
        val (w, h) = video.width to video.height
        val overlay = withContext(Dispatchers.Default) {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                val canvas = Canvas(bmp)
                if (crop.margin > 0f) {
                    canvas.drawColor(crop.frameColorArgb)
                    canvas.drawRect(inner(w, h, crop.margin), Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
                }
                OverlayRenderer.render(context, canvas, w.toFloat(), h.toFloat(), info, style, slice)
            }
        }
        val out = File(File(context.cacheDir, "exports").apply { mkdirs() }, fileName("mp4"))
        return try {
            val track = withContext(Dispatchers.IO) { videoTrack(context, uri) }
            val hdr = track.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0) in setOf(MediaFormat.COLOR_TRANSFER_ST2084, MediaFormat.COLOR_TRANSFER_HLG)
            val modes = if (keepHdr && hdr) {
                listOf(Composition.HDR_MODE_KEEP_HDR, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            } else {
                listOf(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            }
            // Phones only encode these at thumbnail sizes, so videos that use them are written as H.264.
            val codec = MimeTypes.VIDEO_H264.takeIf { track.getString(MediaFormat.KEY_MIME) in setOf(MimeTypes.VIDEO_MP4V, MimeTypes.VIDEO_H263) }
            val written = transformWithFallback(modes, out) { mode -> transform(context, compositionOf(uri, overlay, mode), out, codec, onProgress) }
            onProgress(100)
            val warnings = listOfNotNull(
                // Without an HDR encoder Media3 switches to SDR by itself, so only the result tells.
                "HDR を維持できず SDR に変換しました".takeIf { keepHdr && hdr && !ColorInfo.isTransferHdr(written.colorInfo) },
                shrinkWarning(w to h, written.width to written.height),
            )
            withContext(Dispatchers.IO) {
                if (out.length() == 0L) throw IOException("書き出した動画が空でした")
                Saved(publish(context, out, video = true, "video/mp4", info.taken), warnings.joinToString("、").ifEmpty { null })
            }
        } finally {
            overlay.recycle()
            out.delete()
        }
    }

    /** Tries the HDR [modes] in order until one works. */
    private suspend fun transformWithFallback(modes: List<Int>, out: File, transform: suspend (Int) -> ExportResult): ExportResult {
        var lastError: Throwable? = null
        for (mode in modes) {
            out.delete()
            val result = attempt("Video export failed with HDR mode $mode") { transform(mode) }
            result.onSuccess { return it }
            lastError = result.exceptionOrNull()
        }
        throw lastError ?: IOException("動画の書き出しに失敗しました")
    }

    private fun videoTrack(context: Context, uri: Uri): MediaFormat {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            List(extractor.trackCount, extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }.orFail("動画トラックがありません")
        } finally {
            extractor.release()
        }
    }

    private fun compositionOf(uri: Uri, overlay: Bitmap, hdrMode: Int): Composition {
        val effects = Effects(emptyList(), listOf<Effect>(OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(overlay)))))
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(effects).build()
        return Composition.Builder(EditedMediaItemSequence.Builder(item).build()).setHdrMode(hdrMode).build()
    }

    /** Runs as long as the encoder keeps going, whatever the video's length; Transformer must be polled on its own thread. */
    private suspend fun transform(
        context: Context, composition: Composition, out: File, codec: String?, onProgress: (Int) -> Unit,
    ): ExportResult = withContext(Dispatchers.Main) {
        val done = CompletableDeferred<ExportResult>()
        val transformer = Transformer.Builder(context).apply { codec?.let(::setVideoMimeType) }.addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                done.complete(exportResult)
            }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                done.completeExceptionally(exportException)
            }
        }).build()
        transformer.start(composition, out.absolutePath)
        try {
            // A broken encoder may never report an error, so watch for one that stopped moving.
            val holder = ProgressHolder()
            awaitWhileMoving(done, STALL_MS, POLL_MS) {
                transformer.getProgress(holder)
                onProgress(holder.progress.coerceAtMost(99))
                holder.progress to out.length()
            }
        } finally {
            if (!done.isCompleted) transformer.cancel()
        }
    }

    fun share(context: Context, uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Sukashi Map").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
