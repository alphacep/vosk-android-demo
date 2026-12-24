package org.vosk.demo

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class StudioEngine(private val ctx: Context) {
    fun interface ProgressCb {
        fun onProgress(msg: String)
    }

    private val legDir = File(ctx.filesDir, "nvidia_parakeet_int8")
    private val ultDir = File(ctx.filesDir, "nvidia_parakeet_fp32")

    private var recognizer: OfflineRecognizer? = null
    private var activeTier: String = ""
    private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    private val pcmBuf = ByteArrayOutputStream()

    fun isReady(): Boolean = recognizer != null

    fun init(tier: String, onProgress: ProgressCb) {
        if (recognizer != null && activeTier == tier) return
        recognizer?.release()
        recognizer = null

        val isInt8 = (tier == "legendary")
        val dir = if (isInt8) legDir else ultDir
        val baseUrl = if (isInt8)
            "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/resolve/main/"
        else
            "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2/resolve/main/"
        val files = if (isInt8)
            listOf("tokens.txt", "joiner.int8.onnx", "decoder.int8.onnx", "encoder.int8.onnx")
        else
            listOf("tokens.txt", "joiner.onnx", "decoder.onnx", "encoder.onnx", "encoder.weights")

        dir.mkdirs()
        for (name in files) {
            val f = File(dir, name)
            if (!f.exists() || f.length() < 1024) {
                downloadFile(baseUrl + name, f, name, onProgress)
            }
        }
        onProgress.onProgress(if (isInt8) "Loading Parakeet INT8..." else "Loading Parakeet FP32...")
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(dir, if (isInt8) "encoder.int8.onnx" else "encoder.onnx").absolutePath,
                    decoder = File(dir, if (isInt8) "decoder.int8.onnx" else "decoder.onnx").absolutePath,
                    joiner = File(dir, if (isInt8) "joiner.int8.onnx" else "joiner.onnx").absolutePath
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                modelType = "nemo_transducer",
                numThreads = 4
            )
        )
        recognizer = OfflineRecognizer(assetManager = null, config = config)
        activeTier = tier
    }

    @SuppressLint("MissingPermission")
    fun startRecording() {
        val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        recorder = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        pcmBuf.reset()
        recording = true
        recorder?.startRecording()
        Thread {
            val buf = ByteArray(4096)
            while (recording) {
                val n = recorder?.read(buf, 0, buf.size) ?: 0
                if (n > 0) synchronized(pcmBuf) { pcmBuf.write(buf, 0, n) }
            }
        }.start()
    }

    fun stopAndTranscribe(): String {
        recording = false
        try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
        recorder = null
        val bytes = synchronized(pcmBuf) { pcmBuf.toByteArray() }
        if (bytes.size < 3200 || recognizer == null) return ""
        val samples = FloatArray(bytes.size / 2)
        for (i in samples.indices) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            samples[i] = ((hi shl 8) or lo).toShort() / 32768.0f
        }
        val stream = recognizer!!.createStream()
        stream.acceptWaveform(samples, 16000)
        recognizer!!.decode(stream)
        val text = recognizer!!.getResult(stream).text
        stream.release()
        return text
    }

    fun deleteAllModels() {
        recognizer?.release(); recognizer = null; activeTier = ""
        legDir.deleteRecursively()
        ultDir.deleteRecursively()
    }

    private fun downloadFile(urlStr: String, out: File, label: String, onProgress: ProgressCb) {
        val tmp = File(out.parentFile, out.name + ".part")
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true; connectTimeout = 20000; readTimeout = 30000; connect()
        }
        val total = conn.contentLengthLong
        var read = 0L; var lastMb = -1L
        try {
            conn.inputStream.use { inp ->
                FileOutputStream(tmp).use { fos ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n); read += n
                        val mb = read / (1024 * 1024)
                        if (mb != lastMb) {
                            lastMb = mb
                            val msg = if (total > 0) "$label ${mb}/${total / (1024 * 1024)}MB" else "$label ${mb}MB"
                            onProgress.onProgress(msg)
                        }
                    }
                }
            }
            tmp.renameTo(out)
        } finally { conn.disconnect() }
    }
}
