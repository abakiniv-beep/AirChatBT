package com.airchat.bt.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.roundToInt

data class RecordedVoice(
    val file: File,
    val durationMs: Long,
    val waveform: String
)

class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startTime: Long = 0L
    private var sampleJob: Job? = null
    private val rawSamples = mutableListOf<Float>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _liveLevels = MutableStateFlow<List<Float>>(emptyList())
    val liveLevels: StateFlow<List<Float>> = _liveLevels.asStateFlow()

    fun start(targetFile: File): Boolean {
        stopSilently()
        return runCatching {
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(16000)
            mr.setAudioSamplingRate(16000)
            mr.setAudioChannels(1)
            mr.setMaxDuration(60_000)
            mr.setOutputFile(targetFile.absolutePath)
            mr.prepare()
            mr.start()

            recorder = mr
            outputFile = targetFile
            startTime = System.currentTimeMillis()
            rawSamples.clear()
            _elapsedMs.value = 0L
            _liveLevels.value = emptyList()
            _isRecording.value = true

            sampleJob = scope.launch {
                while (isActive && _isRecording.value) {
                    val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                    val level = (amp / 14000f).coerceIn(0.14f, 1f)
                    rawSamples.add(level)
                    _elapsedMs.value = System.currentTimeMillis() - startTime
                    _liveLevels.value = rawSamples.takeLast(28)
                    delay(65L)
                }
            }
            true
        }.getOrElse {
            stopSilently()
            false
        }
    }

    fun finish(): RecordedVoice? {
        val file = outputFile ?: return null
        val duration = (System.currentTimeMillis() - startTime).coerceAtLeast(300L)
        sampleJob?.cancel()
        sampleJob = null
        val ok = runCatching {
            recorder?.stop()
            recorder?.release()
            true
        }.getOrDefault(false)
        recorder = null
        outputFile = null
        _isRecording.value = false
        _elapsedMs.value = 0L
        _liveLevels.value = emptyList()

        if (!ok || duration < 450L || !file.exists() || file.length() < 200L) {
            file.delete()
            return null
        }

        val bars = compressWaveform(rawSamples, 28)
        return RecordedVoice(file, duration, bars)
    }

    fun cancel() {
        val file = outputFile
        stopSilently()
        file?.delete()
    }

    private fun stopSilently() {
        sampleJob?.cancel()
        sampleJob = null
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        outputFile = null
        _isRecording.value = false
        _elapsedMs.value = 0L
        _liveLevels.value = emptyList()
    }

    private fun compressWaveform(samples: List<Float>, targetBars: Int): String {
        if (samples.isEmpty()) return "3456435764534564354654345434"
        val out = StringBuilder(targetBars)
        for (i in 0 until targetBars) {
            val idx = ((i.toFloat() / targetBars) * samples.size).toInt().coerceIn(0, samples.lastIndex)
            val digit = (samples[idx] * 8f).roundToInt().coerceIn(1, 9)
            out.append(digit)
        }
        return out.toString()
    }
}

class VoicePlayer {
    private var player: MediaPlayer? = null
    private var pollJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _playingId = MutableStateFlow<String?>(null)
    val playingId: StateFlow<String?> = _playingId.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    private val _speed = MutableStateFlow(1f)
    val speed: StateFlow<Float> = _speed.asStateFlow()

    fun toggle(msgId: String, filePath: String) {
        if (_playingId.value == msgId) {
            stop()
            return
        }
        stop()
        val f = File(filePath)
        if (!f.exists() || f.length() == 0L) return

        runCatching {
            val mp = MediaPlayer()
            mp.setDataSource(filePath)
            mp.prepare()
            mp.setOnCompletionListener { stop() }
            mp.start()
            if (_speed.value != 1f) {
                runCatching { mp.playbackParams = mp.playbackParams.setSpeed(_speed.value) }
            }
            player = mp
            _playingId.value = msgId
            _progress.value = 0f

            pollJob = scope.launch {
                while (isActive && player != null) {
                    val p = runCatching {
                        val cur = mp.currentPosition
                        val dur = mp.duration.coerceAtLeast(1)
                        (cur.toFloat() / dur).coerceIn(0f, 1f)
                    }.getOrDefault(0f)
                    _progress.value = p
                    delay(40L)
                }
            }
        }.onFailure { stop() }
    }

    fun cycleSpeed() {
        val next = when (_speed.value) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        _speed.value = next
        player?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.playbackParams = mp.playbackParams.setSpeed(next)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        _playingId.value = null
        _progress.value = 0f
    }
}

fun formatDuration(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(sec / 60L, sec % 60L)
}
