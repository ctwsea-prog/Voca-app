package com.example.voca

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private fun JSONObject.str(key: String): String =
    if (isNull(key)) "" else optString(key).trim()

/** 사전에서 찾은 발음 정보. 모두 비어 있으면 "사전에 없는 단어"라는 뜻입니다. */
data class Pron(val ipa: String, val us: String, val uk: String, val any: String)

/**
 * 사람 발음(mp3)과 발음기호를 Free Dictionary API에서 받아 폰에 저장합니다.
 * - 발음기호/주소 정보: filesDir/pron.json (작음)
 * - 음성 파일: cacheDir/audio (최대 MAX_BYTES, 넘으면 오래 안 쓴 것부터 삭제)
 */
class AudioStore(context: Context) {
    private val dir = File(context.cacheDir, "audio").apply { mkdirs() }
    private val metaFile = File(context.filesDir, "pron.json")
    private val meta = mutableMapOf<String, Pron>()
    private val ipaMap = mutableStateMapOf<String, String>()

    companion object {
        const val MAX_BYTES = 100L * 1024 * 1024
    }

    init {
        try {
            if (metaFile.exists()) {
                val o = JSONObject(metaFile.readText())
                o.keys().forEach { k ->
                    val v = o.getJSONObject(k)
                    val p = Pron(v.str("ipa"), v.str("us"), v.str("uk"), v.str("any"))
                    meta[k] = p
                    if (p.ipa.isNotBlank()) ipaMap[k] = p.ipa
                }
            }
        } catch (_: Exception) {
        }
    }

    // 공백이 들어간 숙어는 사전 조회 없이 기본 TTS로 읽습니다
    private fun keyOf(word: String): String? {
        val k = word.trim().lowercase()
        if (k.isEmpty() || k.any { it.isWhitespace() }) return null
        return k.replace(Regex("[^a-z0-9]"), "_")
    }

    /** 카드에 보여줄 발음기호 (예: /həˈləʊ/). 없으면 빈 문자열. */
    fun ipa(word: String): String {
        val k = keyOf(word) ?: return ""
        val t = ipaMap[k].orEmpty().trim().trim('/', '[', ']')
        return if (t.isEmpty()) "" else "/$t/"
    }

    private fun pickUrl(p: Pron, accent: String): String? {
        val order = if (accent == "uk") listOf(p.uk, p.us, p.any) else listOf(p.us, p.uk, p.any)
        return order.firstOrNull { it.isNotEmpty() }
    }

    private fun fileFor(key: String, url: String) =
        File(dir, "${key}_${Integer.toHexString(url.hashCode())}.mp3")

    /** 이미 폰에 있는 음성 파일을 즉시 돌려줍니다. 없으면 null (네트워크 작업 없음). */
    fun readyFile(word: String, accent: String): File? {
        val key = keyOf(word) ?: return null
        val p = meta[key] ?: return null
        val url = pickUrl(p, accent) ?: return null
        val f = fileFor(key, url)
        return if (f.exists() && f.length() > 0) f else null
    }

    /** 이미 받아 둔 상태인지 (조회가 더 필요 없는지) */
    fun isReady(word: String, accent: String): Boolean {
        val key = keyOf(word) ?: return true
        val p = meta[key] ?: return false
        val url = pickUrl(p, accent) ?: return true
        val f = fileFor(key, url)
        return f.exists() && f.length() > 0
    }

    /**
     * 단어의 음성 파일을 돌려줍니다. 없으면 받아서 저장합니다.
     * 사전에 음성이 없으면 null (→ 기본 TTS로 대체). 인터넷 문제는 IOException.
     */
    suspend fun ensureAudio(word: String, accent: String): File? {
        val key = keyOf(word) ?: return null
        var p = meta[key]
        if (p == null) {
            p = withContext(Dispatchers.IO) { fetchPron(word) }
            meta[key] = p
            if (p.ipa.isNotBlank()) ipaMap[key] = p.ipa
            val json = metaJson()
            withContext(Dispatchers.IO) { metaFile.writeText(json) }
        }
        val url = pickUrl(p, accent) ?: return null
        val f = fileFor(key, url)
        if (f.exists() && f.length() > 0) {
            f.setLastModified(System.currentTimeMillis())
            return f
        }
        withContext(Dispatchers.IO) {
            download(url, f)
            trim()
        }
        return f
    }

    /** (저장된 음성 개수, 전체 바이트) */
    fun usage(): Pair<Int, Long> {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".mp3") } ?: emptyList()
        return files.size to files.sumOf { it.length() }
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
        meta.clear()
        ipaMap.clear()
        metaFile.delete()
    }

    private fun metaJson(): String {
        val o = JSONObject()
        meta.forEach { (k, p) ->
            o.put(k, JSONObject().put("ipa", p.ipa).put("us", p.us).put("uk", p.uk).put("any", p.any))
        }
        return o.toString()
    }

    private fun trim() {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= MAX_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    private fun fetchPron(word: String): Pron {
        val q = URLEncoder.encode(word.trim().lowercase(), "UTF-8")
        val conn = URL("https://api.dictionaryapi.dev/api/v2/entries/en/$q").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            val code = conn.responseCode
            if (code == 404) return Pron("", "", "", "")
            if (code !in 200..299) throw IOException("HTTP $code")
            val text = conn.inputStream.bufferedReader().readText()
            val arr = try { JSONArray(text) } catch (e: Exception) { throw IOException("parse") }

            var ipa = ""
            var us = ""
            var uk = ""
            var any = ""
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                if (ipa.isEmpty()) ipa = e.str("phonetic")
                val ps = e.optJSONArray("phonetics") ?: continue
                for (j in 0 until ps.length()) {
                    val p = ps.optJSONObject(j) ?: continue
                    if (ipa.isEmpty()) ipa = p.str("text")
                    var a = p.str("audio")
                    if (a.isEmpty()) continue
                    if (a.startsWith("//")) a = "https:$a"
                    val low = a.lowercase()
                    if (any.isEmpty()) any = a
                    if (us.isEmpty() && ("-us" in low || "_us_" in low || "/us/" in low)) us = a
                    if (uk.isEmpty() && ("-uk" in low || "_gb_" in low || "/uk/" in low)) uk = a
                }
            }
            return Pron(ipa, us, uk, any)
        } finally {
            conn.disconnect()
        }
    }

    private fun download(url: String, dest: File) {
        val tmp = File(dir, dest.name + ".tmp" + System.nanoTime())
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            if (conn.contentType.orEmpty().startsWith("text/")) throw IOException("not audio")
            conn.inputStream.use { ins ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 2_000_000) throw IOException("too big")
                        out.write(buf, 0, n)
                    }
                }
            }
            if (tmp.length() < 200) throw IOException("empty")
            if (!tmp.renameTo(dest)) tmp.copyTo(dest, overwrite = true)
        } finally {
            tmp.delete()
            conn.disconnect()
        }
    }
}
