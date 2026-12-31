package com.fluorescente.tomomix.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.tomomix.TomomixController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a Tama's screen and sound to an MP4 (H.264 + AAC). The picture is
 * the same frame the page shows, scaled up pixel-sharp; the sound is a copy
 * of exactly what the speaker plays.
 */
class VideoRecorder(private val c: PageController, private val title: String) {
    private val side = 720
    /** The Tomomix card around the screen (Settings → Photos & Videos), or null. */
    private var frame: CaptureFrame? = null
    private lateinit var picture: ScreenPicture
    private var width = side
    private var height = side
    private val fps = 30
    private val sampleRate = if (c is TamaController) c.audioSampleRate() else 44100
    private val tmp = File.createTempFile("tama", ".mp4")
    private lateinit var video: MediaCodec
    private lateinit var audio: MediaCodec
    private lateinit var surface: Surface
    private lateinit var muxer: MediaMuxer
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false
    private val pendingAudio = ArrayList<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    private val pendingVideo = ArrayList<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    private var job: Job? = null
    private var startNs = 0L
    private var audioSamples = 0L
    private var videoBase = -1L
    private val paint = Paint().apply { isFilterBitmap = false }

    // Tomomix makes its sound as one-shot clips: they are queued here.
    private val beeps = ArrayDeque<Short>()

    @Volatile var seconds = 0; private set

    fun start(scope: CoroutineScope, ctx: Context) {
        picture = ScreenPicture(ctx, c)
        frame = CaptureFrame.forCurrentStyle(ctx, c, picture.current())
        width = frame?.width ?: side
        height = frame?.height ?: ((side / c.device.lcdAspect).toInt() and 1.inv()) // even, as H.264 asks
        video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        video.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (frame != null) 6_000_000 else 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = video.createInputSurface()
        video.start()
        audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        audio.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audio.start()
        muxer = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        when (c) {
            is TamaController -> c.setRecording(true)
            is TomomixController -> c.beeper.onPlay = { pcm, rate -> synchronized(beeps) { resample(pcm, rate).forEach { beeps.addLast(it) } } }
        }
        startNs = System.nanoTime()
        job = scope.launch(Dispatchers.Default) {
            var frame = 0L
            val pcm = ShortArray(sampleRate)
            while (isActive) {
                val due = startNs + frame * 1_000_000_000L / fps
                val wait = (due - System.nanoTime()) / 1_000_000
                if (wait > 0) delay(wait)
                drawFrame()
                frame++
                seconds = (frame / fps).toInt()
                feedAudio(pcm)
                drain(false)
            }
        }
    }

    private fun resample(pcm: ShortArray, rate: Int): ShortArray {
        if (rate == sampleRate) return pcm
        val n = (pcm.size.toLong() * sampleRate / rate).toInt()
        return ShortArray(n) { pcm[(it.toLong() * rate / sampleRate).toInt().coerceAtMost(pcm.size - 1)] }
    }

    private fun drawFrame() {
        val bmp: Bitmap = picture.current() ?: return
        val canvas = surface.lockHardwareCanvas()
        try {
            val f = frame
            if (f != null) f.draw(canvas, bmp)
            else {
                canvas.drawColor(android.graphics.Color.BLACK)
                // Whole and in its own shape: a phone game's screen is tall.
                val k = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
                val w = (bmp.width * k).toInt(); val h = (bmp.height * k).toInt()
                val x = (width - w) / 2; val y = (height - h) / 2
                canvas.drawBitmap(bmp, null, Rect(x, y, x + w, y + h), paint)
            }
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }

    /** Keeps the sound in step with the clock: real samples, or silence. */
    private fun feedAudio(buf: ShortArray) {
        val dueSamples = (System.nanoTime() - startNs) * sampleRate / 1_000_000_000L
        var need = (dueSamples - audioSamples).toInt().coerceAtMost(buf.size)
        if (need <= 0) return
        val got: Int
        if (c is TamaController) {
            // Never more than the clock says is due: picture and sound stay in step.
            val chunk = ShortArray(need)
            got = c.takeAudio(chunk)
            chunk.copyInto(buf, 0, 0, got)
        } else synchronized(beeps) {
            var i = 0
            while (i < need && beeps.isNotEmpty()) { buf[i++] = beeps.removeFirst() }
            got = i
        }
        for (i in got until need) buf[i] = 0
        queueAudio(buf, need)
        audioSamples += need
    }

    private fun queueAudio(buf: ShortArray, n: Int) {
        var off = 0
        while (off < n) {
            val idx = audio.dequeueInputBuffer(10_000)
            if (idx < 0) return
            val inBuf = audio.getInputBuffer(idx)!!.order(ByteOrder.LITTLE_ENDIAN)
            val count = minOf(n - off, inBuf.remaining() / 2)
            for (i in 0 until count) inBuf.putShort(buf[off + i])
            val pts = (audioSamples + off) * 1_000_000L / sampleRate
            audio.queueInputBuffer(idx, 0, count * 2, pts, 0)
            off += count
        }
    }

    private fun drain(end: Boolean) {
        drainCodec(video, end, true)
        drainCodec(audio, end, false)
    }

    private fun drainCodec(codec: MediaCodec, end: Boolean, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return else return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (isVideo) videoTrack = muxer.addTrack(codec.outputFormat) else audioTrack = muxer.addTrack(codec.outputFormat)
                    if (videoTrack >= 0 && audioTrack >= 0 && !muxing) {
                        muxer.start(); muxing = true
                        pendingVideo.forEach { muxer.writeSampleData(videoTrack, it.first, it.second) }
                        pendingAudio.forEach { muxer.writeSampleData(audioTrack, it.first, it.second) }
                        pendingVideo.clear(); pendingAudio.clear()
                    }
                }
                idx >= 0 -> {
                    val out = codec.getOutputBuffer(idx)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && isVideo) {
                        // Surface frames carry the system clock: start the track at zero.
                        if (videoBase < 0) videoBase = info.presentationTimeUs
                        info.presentationTimeUs = (info.presentationTimeUs - videoBase).coerceAtLeast(0)
                    }
                    if (info.size > 0) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        if (muxing) muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, out, info)
                        else {
                            val copy = ByteBuffer.allocateDirect(info.size).put(out).apply { flip() }
                            val ci = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
                            (if (isVideo) pendingVideo else pendingAudio).add(copy to ci)
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> return
            }
        }
    }

    /** Stops and saves to Movies/Tomomix. True if a video was saved. */
    suspend fun stop(ctx: Context): Boolean = withContext(Dispatchers.Default) {
        // Wait for the capture loop to really end: it uses the same
        // encoders, and touching them from two threads at once can crash.
        job?.cancelAndJoin(); job = null
        when (c) {
            is TamaController -> c.setRecording(false)
            is TomomixController -> c.beeper.onPlay = null
        }
        runCatching {
            video.signalEndOfInputStream()
            val idx = audio.dequeueInputBuffer(10_000)
            if (idx >= 0) audio.queueInputBuffer(idx, 0, 0, audioSamples * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            repeat(20) { drain(true) }
        }
        val ok = runCatching { if (muxing) muxer.stop() }.isSuccess && muxing
        runCatching { muxer.release(); video.release(); audio.release(); surface.release() }
        if (!ok) { tmp.delete(); return@withContext false }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$title $stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Tomomix")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
        val saved = runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            values.clear(); values.put(MediaStore.Video.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
        }.isSuccess
        tmp.delete()
        saved
    }
}
