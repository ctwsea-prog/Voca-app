package com.example.voca

import android.media.MediaPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/** 사람 발음(mp3)이 있으면 그것을, 없거나 실패하면 폰의 TTS를 재생합니다. */
class Pronouncer(
    private val prefs: Prefs,
    private val store: AudioStore,
    private val scope: CoroutineScope,
    private val tts: Speaker
) {
    private var player: MediaPlayer? = null
    private var job: Job? = null

    fun play(word: String) {
        job?.cancel()
        release()
        job = scope.launch {
            val f = try {
                store.ensureAudio(word, prefs.accent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (f != null) playFile(f, word) else tts.speak(word)
        }
    }

    private fun playFile(f: File, word: String) {
        release()
        val mp = MediaPlayer()
        try {
            mp.setDataSource(f.absolutePath)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener {
                it.release()
                if (player === it) player = null
            }
            mp.setOnErrorListener { m, _, _ ->
                m.release()
                if (player === m) player = null
                f.delete()          // 깨진 파일이면 지우고 기본 TTS로 대신 읽기
                tts.speak(word)
                true
            }
            player = mp
            mp.prepareAsync()
        } catch (e: Exception) {
            mp.release()
            player = null
            tts.speak(word)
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
