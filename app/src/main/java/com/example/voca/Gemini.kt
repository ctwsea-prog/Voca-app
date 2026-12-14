package com.example.voca

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Gemini {
    // 설정의 모델이 없는 이름(404)이거나 무료 사용량이 찼으면(429) 다음 모델을 시도합니다
    private val FALLBACK_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
    )

    private const val STYLE =
        "품사를 괄호 안에 먼저 쓰고(예: (명), (동), (형), (부)), 뜻은 최대 2개까지 쉼표로 구분해. 설명이나 예문은 쓰지 마."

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
        var text = generate(apiKey, preferredModel, prompt, json = true).trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        }
        val out = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(text)
            obj.keys().forEach { k ->
                val v = obj.optString(k).replace("*", "").trim()
                if (v.isNotEmpty()) out[k.trim().lowercase()] = v
            }
        } catch (e: Exception) {
            throw Exception("응답을 해석하지 못했어요")
        }
        return out
    }

    private suspend fun generate(
        apiKey: String, preferredModel: String, prompt: String, json: Boolean
    ): String = withContext(Dispatchers.IO) {
        val models = (listOf(preferredModel.trim()) + FALLBACK_MODELS)
            .filter { it.isNotEmpty() }.distinct()
        val bodyObj = JSONObject().put(
            "contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            )
        )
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
                conn.readTimeout = 60_000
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
                val parts = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts")
                val out = buildString {
                    for (i in 0 until parts.length()) append(parts.getJSONObject(i).optString("text"))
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
