package ai.aixlife.harureel

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.nio.ByteBuffer

val SONGS = listOf(R.raw.song_1 to "곡 1", R.raw.song_2 to "곡 2", R.raw.song_3 to "곡 3")

private const val CUT_US = 2_000_000L
private const val FADE_US = 1_000_000L
private const val CARD_US = 2_000_000L
private const val TITLE_US = 2_000_000L
private const val STALL_MS = 60_000L

/** 마지막 1초 소리 줄이기(16비트 PCM). 위치는 처리한 프레임 수로 센다. */
@UnstableApi
private class FadeOutAudio(private val totalUs: Long) : BaseAudioProcessor() {
    private var frames = 0L

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != androidx.media3.common.C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(f)
        }
        return f
    }

    override fun onFlush() { frames = 0 }

    override fun queueInput(input: ByteBuffer) {
        val ch = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate
        val n = input.remaining()
        val out = replaceOutputBuffer(n)
        val total = totalUs * rate / 1_000_000L
        val fade = FADE_US * rate / 1_000_000L
        while (input.remaining() >= 2 * ch) {
            val left = total - frames
            val g = if (left >= fade) 1f else (left.toFloat() / fade).coerceIn(0f, 1f)
            repeat(ch) { out.putShort((input.short * g).toInt().toShort()) }
            frames++
        }
        out.flip()
    }
}

@UnstableApi
class ExportJob(
    private val ctx: Context,
    private val photos: List<Photo>,
    private val title: String,
    private val dateLine: String,
    private val songRes: Int?,
    private val onProgress: (Float) -> Unit,
    private val onDone: (Uri) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null
    private var running = true

    fun start() {
        val totalUs = photos.size * CUT_US + CARD_US
        val items = ArrayList<EditedMediaItem>()
        photos.forEachIndexed { i, p ->
            val effects = ArrayList<Effect>()
            effects += Presentation.createForWidthAndHeight(VW, VH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            // 느린 확대: 컷마다 100% -> 108%
            effects += MatrixTransformation { t ->
                val s = 1f + 0.08f * ((t - i * CUT_US).toFloat() / CUT_US).coerceIn(0f, 1f)
                android.graphics.Matrix().apply { postScale(s, s) }
            }
            if (i == 0 && title.isNotBlank()) {
                val bmp = titleBitmap(title)
                val shown = StaticOverlaySettings.Builder().build()
                val hidden = StaticOverlaySettings.Builder().setAlphaScale(0f).build()
                effects += OverlayEffect(listOf(object : BitmapOverlay() {
                    override fun getBitmap(presentationTimeUs: Long) = bmp
                    override fun getOverlaySettings(presentationTimeUs: Long) = if (presentationTimeUs < TITLE_US) shown else hidden
                }))
            }
            // 이미지 입력: MIME 을 명시하고 imageDurationMs + frameRate 를 지정해야 이미지 로더를 탄다
            val mi = MediaItem.Builder().setUri(p.uri).setMimeType(p.mime).setImageDurationMs(CUT_US / 1000).build()
            items += EditedMediaItem.Builder(mi)
                .setDurationUs(CUT_US).setFrameRate(30)
                .setEffects(Effects(emptyList(), effects)).build()
        }
        // 끝 기념 카드(2초) + 마지막 1초 페이드아웃
        val cardFile = File(ctx.cacheDir, "harureel_card.png")
        val cb = endCardBitmap(title.ifBlank { dateLine }, dateLine)
        cardFile.outputStream().use { cb.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        cb.recycle()
        val cardMi = MediaItem.Builder().setUri(Uri.fromFile(cardFile)).setMimeType(MimeTypes.IMAGE_PNG)
            .setImageDurationMs(CARD_US / 1000).build()
        items += EditedMediaItem.Builder(cardMi).setDurationUs(CARD_US).setFrameRate(30)
            .setEffects(Effects(emptyList(), listOf(
                Presentation.createForWidthAndHeight(VW, VH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                RgbMatrix { t, _ ->
                    val k = (1f - (t - (photos.size * CUT_US + CARD_US - FADE_US)).toFloat() / FADE_US).coerceIn(0f, 1f)
                    floatArrayOf(k, 0f, 0f, 0f, 0f, k, 0f, 0f, 0f, 0f, k, 0f, 0f, 0f, 0f, 1f)
                },
            ))).build()
        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences += EditedMediaItemSequence.Builder(items).build()
        if (songRes != null) {
            val music = MediaItem.Builder()
                .setUri("android.resource://${ctx.packageName}/$songRes")
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setEndPositionMs(totalUs / 1000).build(),
                ).build()
            val em = EditedMediaItem.Builder(music)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(FadeOutAudio(totalUs)), emptyList()))
                .build()
            sequences += EditedMediaItemSequence.Builder(em).build()
        }
        val composition = Composition.Builder(sequences).build()

        val tmp = File(ctx.cacheDir, "harureel_out.mp4").also { it.delete() }
        val t = Transformer.Builder(ctx).setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    running = false
                    runCatching { onDone(saveToMovies(tmp)) }.onFailure { onError("저장 실패: ${it.message}") }
                    tmp.delete()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) {
                    running = false
                    onError("영상 만들기 실패: ${e.errorCodeName} ${e.message}")
                }
            }).build()
        transformer = t
        t.start(composition, tmp.absolutePath)
        poll()
    }

    private var lastProgress = -1
    private var lastChange = android.os.SystemClock.elapsedRealtime()

    private fun poll() {
        val t = transformer ?: return
        if (!running) return
        val h = ProgressHolder()
        if (t.getProgress(h) != Transformer.PROGRESS_STATE_NOT_STARTED) {
            onProgress(h.progress / 100f)
            if (h.progress != lastProgress) { lastProgress = h.progress; lastChange = android.os.SystemClock.elapsedRealtime() }
        }
        if (android.os.SystemClock.elapsedRealtime() - lastChange > STALL_MS) {
            running = false
            t.cancel()
            onError("영상 만들기가 ${STALL_MS / 1000}초 동안 진행되지 않아 중단했어요")
            return
        }
        main.postDelayed({ poll() }, 250)
    }

    fun cancel() { running = false; transformer?.cancel() }

    private fun saveToMovies(src: File): Uri {
        val name = "하루릴_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.KOREA).format(java.util.Date()) + ".mp4"
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/하루릴")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: error("MediaStore insert 실패")
        r.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o) } }
        r.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return uri
    }
}
