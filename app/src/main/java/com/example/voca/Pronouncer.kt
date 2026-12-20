package com.example.voca

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * 폰에 이미 받아 둔 사람 발음(mp3)이 있으면 바로 재생하고,
 * 아직 없으면 기다리지 않고 즉시 폰 TTS로 읽어 줍니다. (사람 발음은 뒤에서 받아 둠)
 */
class Pronouncer(
    private val prefs: Prefs,
    private val store: AudioStore,
    private val scope: CoroutineScope,
    private val tts: Speaker
) {
    private var player: MediaPlayer? = null
    private val inFlight = mutableSetOf<String>()

    fun play(word: String) {
        release()
        val accent = prefs.accent
        val f = store.readyFile(word, accent)
        if (f != null) {
            playFile(f, word)
            scope.launch(Dispatchers.IO) { f.setLastModified(System.currentTimeMillis()) }
        } else {
            tts.speak(word, prefs.speed)
            val k = word.trim().lowercase()
            if (inFlight.add(k)) {
                scope.launch {
                    try {
                        store.ensureAudio(word, accent)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                    } finally {
                        inFlight.remove(k)
                    }
                }
            }
        }
    }

    /** 예문 문장 읽기 (폰 TTS) */
    fun playSentence(text: String) {
        release()
        tts.speak(text, prefs.speed)
    }

    private fun playFile(f: File, word: String) {
        val speed = prefs.speed
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(f.absolutePath)
            mp.setOnPreparedListener { m ->
                if (speed != 1.0f) {
                    try {
                        m.playbackParams = PlaybackParams().setSpeed(speed)
                    } catch (_: Exception) {
                    }
                }
                m.start()
            }
            mp.setOnCompletionListener {
                it.release()
                if (player === it) player = null
            }
            mp.setOnErrorListener { m, _, _ ->
                m.release()
                if (player === m) player = null
                f.delete()          // 깨진 파일이면 지우고 기본 TTS로 대신 읽기
                tts.speak(word, prefs.speed)
                true
            }
            player = mp
            mp.prepareAsync()
        } catch (e: Exception) {
            mp.release()
            player = null
            tts.speak(word, prefs.speed)
        }
    }

    fun release() {
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
    }
}
