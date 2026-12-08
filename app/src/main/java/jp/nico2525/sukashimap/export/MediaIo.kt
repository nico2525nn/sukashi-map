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
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.CropFrameSettings
import jp.nico2525.sukashimap.model.ExportFormat
import jp.nico2525.sukashimap.model.LocationDisplay
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.render.MapSlice
import jp.nico2525.sukashimap.render.OverlayRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

data class MediaMeta(val coord: Coord?, val taken: LocalDateTime?)

data class VideoInfo(val width: Int, val height: Int, val durationMs: Long, val meta: MediaMeta)

/**
 * The capture location that may be written to exported EXIF: only a real photo coordinate whose label is shown.
 * Departure/arrival coordinates are never substituted — that would leak the wrong place as the camera position.
 */
internal fun exifLocationFor(info: TransportInfo): Coord? = info.photo.coord?.takeIf { info.photo.display != LocationDisplay.NONE }

private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

object MediaIo {
    fun isVideo(context: Context, uri: Uri): Boolean =
        context.contentResolver.getType(uri).orEmpty().startsWith("video/") || uri.toString().endsWith(".mp4", ignoreCase = true)

    /**
     * Decodes once, already oriented, sampled so the long edge is at most [maxEdge] and the area at most
     * [maxPixels]. JPEG sampling happens inside the decoder, so a 12 MP preview never allocates 12 MP.
     */
    suspend fun decode(context: Context, uri: Uri, maxEdge: Int, maxPixels: Long = 12_000_000L): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                var sample = 1
                val (w, h) = info.size.width to info.size.height
                while (max(w, h) / sample > maxEdge || (w.toLong() / sample) * (h / sample) > maxPixels) sample *= 2
                // Power-of-two sampling happens inside the JPEG decoder; an arbitrary target size costs a rescale pass.
                decoder.setTargetSampleSize(sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()
    }

    /** Downscaled copy for thumbnails (crop preview, eyedropper). */
    fun thumbnail(source: Bitmap, maxEdge: Int): Bitmap {
        val scale = maxEdge.toFloat() / max(source.width, source.height)
        if (scale >= 1f) return source
        val (w, h) = (source.width * scale).roundToInt().coerceAtLeast(1) to (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    suspend fun readVideo(context: Context, uri: Uri): VideoInfo = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            fun int(key: Int) = retriever.extractMetadata(key)?.toIntOrNull()
            val w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: 1920
            val h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: 1080
            val rotated = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in setOf(90, 270)
            val iso6709 = Regex("""([+-]\d+\.\d+)([+-]\d+\.\d+)""").find(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION).orEmpty())
            val coord = iso6709?.let { m -> Coord(m.groupValues[2].toDouble(), m.groupValues[1].toDouble()) }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            VideoInfo(if (rotated) h else w, if (rotated) w else h, duration, MediaMeta(coord, null))
        } catch (_: RuntimeException) {
            VideoInfo(1920, 1080, 0L, MediaMeta(null, null))
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Reads GPS and capture time. Photo-picker URIs can redact GPS (Android 13+) or hand out non-seekable streams,
     * so the unredacted MediaStore original and a file descriptor are tried before the plain stream.
     */
    suspend fun readPhotoMeta(context: Context, uri: Uri): MediaMeta = withContext(Dispatchers.IO) {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.let {
                    runCatching { MediaStore.setRequireOriginal(it) }.getOrNull()?.let(::add)
                    add(it)
                }
            }
            runCatching { MediaStore.setRequireOriginal(uri) }.getOrNull()?.let(::add)
            add(uri)
        }.distinct()
        val reads = candidates.asSequence().flatMap { target ->
            sequenceOf(
                { context.contentResolver.openFileDescriptor(target, "r")?.use { ExifInterface(it.fileDescriptor).meta() } },
                { context.contentResolver.openInputStream(target)?.use { ExifInterface(it).meta() } },
            )
        }.mapNotNull { read -> runCatching(read).getOrNull() }
        var coord: Coord? = null
        var taken: LocalDateTime? = null
        for (meta in reads) {
            coord = coord ?: meta.coord
            taken = taken ?: meta.taken
            if (coord != null && taken != null) break
        }
        MediaMeta(coord, taken)
    }

    private fun ExifInterface.meta(): MediaMeta {
        val latLong = runCatching { latLong }.getOrNull()
        val stamp = getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: getAttribute(ExifInterface.TAG_DATETIME)
        val taken = stamp?.let { runCatching { LocalDateTime.parse(it.take(19), EXIF_TIME) }.getOrNull() }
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

    suspend fun exportPhoto(context: Context, uri: Uri, job: Job, format: ExportFormat): Uri? =
        withContext(Dispatchers.Default) {
            val (info, style, crop, slice, keepHdr) = job
            val source = decode(context, uri, maxEdge = 4600) ?: return@withContext null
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
                if (format == ExportFormat.JPEG_95) writeExif(file, info)
                publish(context, file, video = false, format.mimeType, info.taken)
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

    private fun writeExif(file: File, info: TransportInfo) = runCatching {
        val exif = ExifInterface(file)
        val stamp = info.taken.withSecond(0).format(EXIF_TIME)
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Sukashi Map")
        listOf(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_DIGITIZED).forEach { exif.setAttribute(it, stamp) }
        exifLocationFor(info)?.let { exif.setLatLong(it.lat, it.lon) }
        exif.saveAttributes()
    }

    private fun fileName(extension: String) =
        "SukashiMap_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.$extension"

    /** Copies [file] into Pictures/ or Movies/SukashiMap through a pending MediaStore row. */
    private fun publish(context: Context, file: File, video: Boolean, mime: String, taken: LocalDateTime): Uri? {
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val dir = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.DATE_TAKEN, taken.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/SukashiMap")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val dest = resolver.insert(collection, values) ?: return null
        return runCatching {
            val out = resolver.openOutputStream(dest) ?: throw IOException("保存先を開けませんでした")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
            val published = resolver.update(dest, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if (published <= 0) throw IOException("保存したファイルを公開できませんでした")
            dest
        }.onFailure { resolver.delete(dest, null, null) }.getOrThrow()
    }

    /** Original-resolution MP4 with HDR kept when possible, falling back to an OpenGL tone-map to SDR. */
    suspend fun exportVideo(context: Context, uri: Uri, job: Job): Uri? {
        val (info, style, crop, slice, keepHdr) = job
        val video = readVideo(context, uri)
        val (w, h) = video.width.coerceAtLeast(320) to video.height.coerceAtLeast(320)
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
        // A broken encoder may never report an error; bound each attempt so the UI cannot hang.
        val timeout = (video.durationMs * 3L + 20_000L).coerceIn(25_000L, 240_000L)
        return try {
            val modes = if (keepHdr) {
                listOf(Composition.HDR_MODE_KEEP_HDR, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            } else {
                listOf(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            }
            transformWithFallback(context, uri, overlay, out, modes, timeout)
            withContext(Dispatchers.IO) { if (out.length() == 0L) null else publish(context, out, video = true, "video/mp4", info.taken) }
        } finally {
            overlay.recycle()
            out.delete()
        }
    }

    private suspend fun transformWithFallback(context: Context, uri: Uri, overlay: Bitmap, out: File, modes: List<Int>, timeout: Long) {
        var lastError: ExportException? = null
        for (mode in modes) {
            out.delete()
            try {
                return withTimeout(timeout) { transform(context, uri, overlay, out, mode) }
            } catch (error: ExportException) {
                lastError = error
            }
        }
        throw lastError ?: IOException("動画の書き出しに失敗しました")
    }

    private suspend fun transform(context: Context, uri: Uri, overlay: Bitmap, out: File, hdrMode: Int) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val effects = Effects(emptyList(), listOf<Effect>(OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(overlay)))))
            val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(effects).build()
            val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build()).setHdrMode(hdrMode).build()
            val transformer = Transformer.Builder(context).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = cont.resume(Unit)
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                    cont.resumeWithException(exportException)
            }).build()
            transformer.start(composition, out.absolutePath)
            cont.invokeOnCancellation { transformer.cancel() }
        }
    }

    fun share(context: Context, uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Sukashi Map").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
