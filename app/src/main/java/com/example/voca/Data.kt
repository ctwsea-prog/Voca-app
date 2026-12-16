package com.example.voca

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Word(val id: Long, val en: String, val ko: String, val wrong: Boolean = false)
data class Book(val date: String, val words: List<Word>)

/** 날짜별 단어집을 폰 안의 파일(books.json)에 저장합니다. */
class Repo(context: Context) {
    private val file = File(context.filesDir, "books.json")
    private val cacheFile = File(context.filesDir, "meanings.json")
    private val cache: MutableMap<String, String> = loadCache()

    var books by mutableStateOf(load())
        private set

    private fun load(): List<Book> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ws = o.getJSONArray("words")
                Book(o.getString("date"), (0 until ws.length()).map { j ->
                    val w = ws.getJSONObject(j)
                    Word(w.getLong("id"), w.getString("en"), w.getString("ko"), w.optBoolean("wrong", false))
                })
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    // ---- 뜻 기억장: 한 번 찾은(또는 직접 적은) 뜻은 다음에 요청 없이 바로 씁니다 ----
    private fun loadCache(): MutableMap<String, String> {
        val m = mutableMapOf<String, String>()
        try {
            if (cacheFile.exists()) {
                val o = JSONObject(cacheFile.readText())
                o.keys().forEach { k -> m[k] = o.getString(k) }
            }
        } catch (_: Exception) {
        }
        return m
    }

    fun cached(en: String): String? = cache[en.trim().lowercase()]?.takeIf { it.isNotBlank() }

    fun rememberMeaning(en: String, ko: String) {
        if (en.isBlank() || ko.isBlank()) return
        cache[en.trim().lowercase()] = ko.trim()
        try {
            val o = JSONObject()
            cache.forEach { (k, v) -> o.put(k, v) }
            cacheFile.writeText(o.toString())
        } catch (_: Exception) {
        }
    }

    private fun persist() {
        try {
            val arr = JSONArray()
            books.forEach { b ->
                val ws = JSONArray()
                b.words.forEach { w ->
                    ws.put(
                        JSONObject().put("id", w.id).put("en", w.en).put("ko", w.ko).put("wrong", w.wrong)
                    )
                }
                arr.put(JSONObject().put("date", b.date).put("words", ws))
            }
            file.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    private fun update(date: String, f: (List<Word>) -> List<Word>) {
        books = books.map { if (it.date == date) it.copy(words = f(it.words)) else it }
        persist()
    }

    fun ensureBook(date: String) {
        if (books.none { it.date == date }) {
            books = books + Book(date, emptyList())
            persist()
        }
    }

    fun deleteBook(date: String) {
        books = books.filter { it.date != date }
        persist()
    }

    // 새 단어는 목록 맨 앞에 들어갑니다
    fun addWord(date: String, w: Word) {
        rememberMeaning(w.en, w.ko)
        update(date) { listOf(w) + it }
    }

    /** 사진 인식 결과를 단어집에 추가 (이미 있는 단어는 건너뜀). 추가된 개수를 돌려줍니다. */
    fun addWords(date: String, ws: List<Word>): Int {
        ensureBook(date)
        val have = books.find { it.date == date }?.words.orEmpty().map { it.en.lowercase() }.toSet()
        val fresh = ws.filter { it.en.lowercase() !in have }.distinctBy { it.en.lowercase() }
        fresh.forEach { rememberMeaning(it.en, it.ko) }
        if (fresh.isNotEmpty()) update(date) { fresh + it }
        return fresh.size
    }

    fun editWord(date: String, id: Long, en: String, ko: String) {
        rememberMeaning(en, ko)
        update(date) { l -> l.map { if (it.id == id) it.copy(en = en, ko = ko) else it } }
    }

    // 직접 입력한 뜻이 있으면 자동 뜻으로 덮어쓰지 않습니다
    fun fillMeaningIfBlank(date: String, id: Long, ko: String) {
        update(date) { l -> l.map { if (it.id == id && it.ko.isBlank()) it.copy(ko = ko) else it } }
    }

    /** 5지선다 오답 보기로 쓸 수 있는 모든 뜻 (모든 단어집 + 기억해 둔 뜻) */
    fun allMeanings(): List<String> =
        (books.flatMap { b -> b.words.map { it.ko } } + cache.values)
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** 테스트 결과로 오답 표시를 갱신 (틀림 = true, 맞힘 = false) */
    fun markWrong(date: String, flags: Map<Long, Boolean>) =
        update(date) { l -> l.map { w -> flags[w.id]?.let { w.copy(wrong = it) } ?: w } }

    fun deleteWord(date: String, id: Long) =
        update(date) { l -> l.filter { it.id != id } }
}

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiKey: String
        get() = p.getString("api_key", "") ?: ""
        set(v) { p.edit().putString("api_key", v).apply() }

    var model: String
        get() = p.getString("model", "gemini-3.5-flash-lite") ?: ""
        set(v) { p.edit().putString("model", v).apply() }

    // 발음 우선 순위: "us"(미국) 또는 "uk"(영국)
    var accent: String
        get() = p.getString("accent", "us") ?: "us"
        set(v) { p.edit().putString("accent", v).apply() }

    // 발음 재생 속도 (1.0 = 보통, 0.8 = 느리게, 0.6 = 아주 느리게)
    var speed: Float
        get() = p.getFloat("speed", 0.8f)
        set(v) { p.edit().putFloat("speed", v).apply() }

    // 앱 전용 볼륨: 켜면 앱을 여는 동안 미디어 볼륨을 appVolume(0~1)으로 맞춤
    var volumeEnabled: Boolean
        get() = p.getBoolean("vol_on", false)
        set(v) { p.edit().putBoolean("vol_on", v).apply() }

    var appVolume: Float
        get() = p.getFloat("vol_level", 0.6f)
        set(v) { p.edit().putFloat("vol_level", v).apply() }
}
