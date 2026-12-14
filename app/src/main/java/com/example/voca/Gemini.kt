package com.example.voca

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 프린트물에서 읽은 한 줄. guess=영어를 AI가 짐작함, child=아이가 손글씨로 쓴 답, wrong=아이 답이 틀림 */
data class ScanRow(
    val en: String,
    val ko: String,
    val guess: Boolean,
    val child: String,
    val wrong: Boolean
)

private fun JSONObject.str(key: String): String =
    if (isNull(key)) "" else optString(key).replace("*", "").trim()

object Gemini {
    // 설정의 모델이 없는 이름(404)이거나 무료 사용량이 찼으면(429) 다음 모델을 시도합니다
    private val FALLBACK_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
    )

    private const val STYLE =
        "품사를 괄호 안에 먼저 쓰고(예: (명), (동), (형), (부)), 뜻은 최대 2개까지 쉼표로 구분해. 설명이나 예문은 쓰지 마."

    private const val SCAN_PROMPT =
        "이 사진은 영어 단어 프린트물(단어장 또는 철자 시험지)이야. 인쇄된 글자와 손글씨를 모두 읽어서, " +
            "위에서 아래 순서대로 단어 목록을 JSON 배열로만 답해. " +
            "각 항목 형식: {\"en\": 영단어, \"ko\": 한국어 뜻, \"guess\": true/false, \"child\": 문자열, \"wrong\": true/false}\n" +
            "규칙:\n" +
            "1) 영어와 뜻이 모두 인쇄돼 있으면 보이는 그대로 en, ko에 넣고 guess=false, child=\"\", wrong=false.\n" +
            "2) 영어 단어만 있으면 en은 그대로 쓰고, ko는 가장 대표적인 한국어 뜻을 채워. " +
            "품사를 괄호 안에 먼저 쓰고((명),(동),(형),(부)), 뜻은 최대 2개까지 쉼표로 구분해. guess=false.\n" +
            "3) 한국어 뜻만 있고 영어 칸이 비어 있거나 아이가 손글씨로 영어를 쓴 철자 시험지라면, " +
            "뜻과 힌트(첫 글자, 글자 수, 품사)에 맞는 올바른 영어 철자를 en에 넣고 guess=true로 해. " +
            "아이가 손글씨로 쓴 답이 있으면 읽은 그대로 child에 넣고, 정답 en과 다르면 wrong=true, 같으면 false. " +
            "아이가 쓴 답이 없으면 child=\"\", wrong=false.\n" +
            "4) 번호, 제목, 이름, 날짜처럼 단어가 아닌 글자는 넣지 마. 읽을 수 없는 항목은 건너뛰어.\n" +
            "5) 영어 단어는 소문자 원형이 아니라 프린트물에 적힌 그대로 써."

    /** 영단어 하나의 대표 뜻 (요청 1회) */
    suspend fun meaning(apiKey: String, preferredModel: String, word: String): String {
        val prompt = "영어 단어 또는 숙어 \"$word\"의 가장 대표적인 한국어 뜻을 학생용 단어장처럼 알려줘. " +
            "$STYLE 한 줄로만 답해. 예: (명) 사과"
        val out = generate(apiKey, preferredModel, prompt, json = false).replace("*", "").trim()
        if (out.isEmpty()) throw Exception("빈 응답이 왔어요")
        return out
    }

    /** 여러 단어의 대표 뜻을 요청 1회로 받아옵니다. 결과 키는 소문자 단어. */
    suspend fun meanings(apiKey: String, preferredModel: String, words: List<String>): Map<String, String> {
        val list = words.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (list.isEmpty()) return emptyMap()
        val prompt = "다음 영어 단어(또는 숙어) 각각의 가장 대표적인 한국어 뜻을 학생용 단어장처럼 알려줘. " +
            "$STYLE 반드시 JSON 객체로만 답하고, 키는 입력한 단어 그대로, 값은 뜻 문자열이야. " +
            "예: {\"apple\": \"(명) 사과\"}\n단어 목록: ${JSONArray(list)}"
        val text = stripFences(generate(apiKey, preferredModel, prompt, json = true))
        val out = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(text)
            obj.keys().forEach { k ->
                val v = obj.str(k)
                if (v.isNotEmpty()) out[k.trim().lowercase()] = v
            }
        } catch (e: Exception) {
            throw Exception("응답을 해석하지 못했어요")
        }
        return out
    }

    /** 프린트물 사진 한 장을 요청 1회로 단어 목록으로 바꿉니다. */
    suspend fun scanSheet(apiKey: String, preferredModel: String, jpeg: ByteArray): List<ScanRow> {
        val text = stripFences(generate(apiKey, preferredModel, SCAN_PROMPT, json = true, image = jpeg))
        val arr: JSONArray = try {
            if (text.startsWith("[")) JSONArray(text) else {
                val o = JSONObject(text)
                var found: JSONArray? = null
                o.keys().forEach { k -> if (found == null) found = o.optJSONArray(k) }
                found ?: throw Exception("no array")
            }
        } catch (e: Exception) {
            throw Exception("응답을 해석하지 못했어요")
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val en = o.str("en")
            if (en.isEmpty()) null
            else ScanRow(en, o.str("ko"), o.optBoolean("guess", false), o.str("child"), o.optBoolean("wrong", false))
        }
    }

    private fun stripFences(raw: String): String {
        var t = raw.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        }
        return t
    }

    private suspend fun generate(
        apiKey: String, preferredModel: String, prompt: String, json: Boolean, image: ByteArray? = null
    ): String = withContext(Dispatchers.IO) {
        val models = (listOf(preferredModel.trim()) + FALLBACK_MODELS)
            .filter { it.isNotEmpty() }.distinct()
        val parts = JSONArray()
        if (image != null) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", "image/jpeg")
                        .put("data", Base64.encodeToString(image, Base64.NO_WRAP))
                )
            )
        }
        parts.put(JSONObject().put("text", prompt))
        val bodyObj = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
        if (json) bodyObj.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val body = bodyObj.toString()

        var lastError = "사용할 수 있는 모델을 찾지 못했어요"
        for (m in models) {
            val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
                .openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", apiKey)
                conn.connectTimeout = 10_000
                conn.readTimeout = 90_000
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray()) }

                val code = conn.responseCode
                if (code == 404) {
                    lastError = "모델 이름($m)을 찾을 수 없어요"
                    continue
                }
                if (code == 429) {
                    lastError = "무료 사용량을 초과했어요 (429)"
                    continue
                }
                if (code !in 200..299) {
                    throw Exception(
                        when (code) {
                            400, 403 -> "API 키를 확인해 주세요 ($code)"
                            else -> "서버 오류 ($code)"
                        }
                    )
                }
                val text = conn.inputStream.bufferedReader().readText()
                val rp = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts")
                val out = buildString {
                    for (i in 0 until rp.length()) append(rp.getJSONObject(i).optString("text"))
                }.trim()
                if (out.isEmpty()) throw Exception("빈 응답이 왔어요")
                return@withContext out
            } finally {
                conn.disconnect()
            }
        }
        throw Exception(lastError)
    }
}
