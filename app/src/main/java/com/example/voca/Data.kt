package com.example.voca

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Word(
    val id: Long,
    val en: String,
    val ko: String,
    val wrong: Boolean = false,
    val ex: String = "",      // 영어 예문
    val exKo: String = ""     // 예문 한국어 해석
)

data class Book(val date: String, val words: List<Word>)

/** 날짜별 단어집을 폰 안의 파일(books.json)에 저장합니다. */
class Repo(context: Context) {
    private val file = File(context.filesDir, "books.json")
    private val cacheFile = File(context.filesDir, "meanings.json")
    private val exFile = File(context.filesDir, "examples.json")
    private val cache: MutableMap<String, String> = loadCache()
    private val exCache: MutableMap<String, Pair<String, String>> = loadExCache()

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
                    Word(
                        w.getLong("id"), w.getString("en"), w.getString("ko"),
                        w.optBoolean("wrong", false),
                        w.optString("ex", ""), w.optString("exKo", "")
                    )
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

    // ---- 예문 기억장 ----
    private fun loadExCache(): MutableMap<String, Pair<String, String>> {
        val m = mutableMapOf<String, Pair<String, String>>()
        try {
            if (exFile.exists()) {
                val o = JSONObject(exFile.readText())
                o.keys().forEach { k ->
                    val v = o.getJSONObject(k)
                    m[k] = v.optString("ex", "") to v.optString("exKo", "")
                }
            }
        } catch (_: Exception) {
        }
        return m
    }

    /** (영어 예문, 한국어 해석) */
    fun cachedExample(en: String): Pair<String, String>? =
        exCache[en.trim().lowercase()]?.takeIf { it.first.isNotBlank() }

    fun rememberExample(en: String, ex: String, exKo: String) {
        if (en.isBlank() || ex.isBlank()) return
        exCache[en.trim().lowercase()] = ex.trim() to exKo.trim()
        try {
            val o = JSONObject()
            exCache.forEach { (k, v) -> o.put(k, JSONObject().put("ex", v.first).put("exKo", v.second)) }
            exFile.writeText(o.toString())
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
                        JSONObject().put("id", w.id).put("en", w.en).put("ko", w.ko)
                            .put("wrong", w.wrong).put("ex", w.ex).put("exKo", w.exKo)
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

    private fun remember(w: Word) {
        rememberMeaning(w.en, w.ko)
        rememberExample(w.en, w.ex, w.exKo)
    }

    // 새 단어는 목록 맨 앞에 들어갑니다
    fun addWord(date: String, w: Word) {
        remember(w)
        update(date) { listOf(w) + it }
    }

    /** 사진 인식 결과를 단어집에 추가 (이미 있는 단어는 건너뜀). 추가된 개수를 돌려줍니다. */
    fun addWords(date: String, ws: List<Word>): Int {
        ensureBook(date)
        val have = books.find { it.date == date }?.words.orEmpty().map { it.en.lowercase() }.toSet()
        val fresh = ws.filter { it.en.lowercase() !in have }.distinctBy { it.en.lowercase() }
        fresh.forEach { remember(it) }
        if (fresh.isNotEmpty()) update(date) { fresh + it }
        return fresh.size
    }

    /** 5지선다 오답 보기로 쓸 수 있는 모든 뜻 (모든 단어집 + 기억해 둔 뜻) */
    fun allMeanings(): List<String> =
        (books.flatMap { b -> b.words.map { it.ko } } + cache.values)
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** 테스트 결과로 오답 표시를 갱신 (틀림 = true, 맞힘 = false) */
    fun markWrong(date: String, flags: Map<Long, Boolean>) =
        update(date) { l -> l.map { w -> flags[w.id]?.let { w.copy(wrong = it) } ?: w } }

    fun editWord(date: String, id: Long, en: String, ko: String, ex: String, exKo: String) {
        rememberMeaning(en, ko)
        rememberExample(en, ex, exKo)
        update(date) { l ->
            l.map { if (it.id == id) it.copy(en = en, ko = ko, ex = ex, exKo = exKo) else it }
        }
    }

    /** 비어 있는 칸만 채웁니다 (직접 입력한 뜻/예문은 덮어쓰지 않음) */
    fun fillIfBlank(date: String, id: Long, ko: String, ex: String, exKo: String) {
        update(date) { l ->
            l.map { w ->
                if (w.id != id) w else w.copy(
                    ko = if (w.ko.isBlank() && ko.isNotBlank()) ko else w.ko,
                    ex = if (w.ex.isBlank() && ex.isNotBlank()) ex else w.ex,
                    exKo = if (w.ex.isBlank() && ex.isNotBlank()) exKo else w.exKo
                )
            }
        }
    }

    /** 순서 편집 결과 저장: ids 순서대로 정렬 (목록에 없는 단어는 뒤에 그대로) */
    fun setOrder(date: String, ids: List<Long>) = update(date) { l ->
        val byId = l.associateBy { it.id }
        val set = ids.toSet()
        ids.mapNotNull { byId[it] } + l.filter { it.id !in set }
    }

    /** 카드 순서 바꾸기: delta=-1 위로, +1 아래로 */
    fun moveWord(date: String, id: Long, delta: Int) = update(date) { l ->
        val i = l.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in l.indices) l else l.toMutableList().apply { add(j, removeAt(i)) }
    }

    fun moveToEdge(date: String, id: Long, top: Boolean) = update(date) { l ->
        val w = l.find { it.id == id }
        if (w == null) l else {
            val rest = l.filter { it.id != id }
            if (top) listOf(w) + rest else rest + w
        }
    }

    /** mode: "abc"(알파벳순), "wrong"(오답 먼저), "nomeaning"(뜻 없는 단어 먼저), "reverse"(뒤집기) */
    fun sortWords(date: String, mode: String) = update(date) { l ->
        when (mode) {
            "abc" -> l.sortedBy { it.en.lowercase() }
            "wrong" -> l.sortedByDescending { it.wrong }
            "nomeaning" -> l.sortedByDescending { it.ko.isBlank() }
            "reverse" -> l.reversed()
            else -> l
        }
    }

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

    // 예문 난이도: "low"(초등 저학년), "high"(초등 고학년), "mid"(중등)
    var level: String
        get() = p.getString("level", "high") ?: "high"
        set(v) { p.edit().putString("level", v).apply() }

    // 카드에서 예문을 항상 펼쳐서 보기
    var showExamples: Boolean
        get() = p.getBoolean("show_ex", false)
        set(v) { p.edit().putBoolean("show_ex", v).apply() }
}
