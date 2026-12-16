package com.example.voca

import android.content.Context
import android.media.AudioManager

/**
 * "앱 전용 볼륨": 앱이 화면에 있는 동안만 미디어 볼륨을 정해 둔 값으로 맞추고,
 * 앱을 나가면 원래 볼륨으로 되돌립니다. (안드로이드에는 앱별 볼륨 기능이 없어서 이렇게 흉내 냅니다)
 */
class AppVolume(context: Context, private val prefs: Prefs) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val stream = AudioManager.STREAM_MUSIC
    private var saved = -1          // 앱에 들어오기 전 볼륨 (-1 = 지금 적용 중 아님)

    private fun max() = audio.getStreamMaxVolume(stream)

    private fun setLevel(v: Float) {
        val m = max()
        audio.setStreamVolume(stream, Math.round(v * m).coerceIn(0, m), 0)
    }

    fun onResume() {
        if (prefs.volumeEnabled && saved < 0) enter()
    }

    fun onPause() {
        if (saved >= 0) leave()
    }

    /** 설정 화면에서 켜고 끄거나 값을 바꿨을 때 즉시 반영 */
    fun refresh() {
        try {
            if (prefs.volumeEnabled) {
                if (saved < 0) enter() else setLevel(prefs.appVolume)
            } else if (saved >= 0) {
                audio.setStreamVolume(stream, saved, 0)
                saved = -1
            }
        } catch (_: Exception) {
        }
    }

    private fun enter() {
        try {
            saved = audio.getStreamVolume(stream)
            setLevel(prefs.appVolume)
        } catch (_: Exception) {
            saved = -1
        }
    }

    private fun leave() {
        try {
            val cur = audio.getStreamVolume(stream)
            // 앱 안에서 볼륨 버튼으로 바꾼 값도 다음을 위해 기억 (0=음소거는 기억하지 않음)
            if (cur > 0) prefs.appVolume = cur.toFloat() / max()
            audio.setStreamVolume(stream, saved, 0)
        } catch (_: Exception) {
        }
        saved = -1
    }
}
