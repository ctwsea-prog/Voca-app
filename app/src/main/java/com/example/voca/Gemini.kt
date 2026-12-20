package com.example.voca

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    val wrong: Boolean,
    val ex: String = "",
    val exKo: String = ""
)

/** 단어 하나의 뜻 + 예문 */
data class Entry(val ko: String, val ex: String, val exKo: String)

private fun JSONObject.str(key: String): String =
    if (isNull(key)) "" else optString(key).replace("*", "").trim()

object Gemini {
    // 설정의 모델이 없는 이름(404)이거나 무료 사용량이 찼으면(429) 다음 모델을 시도합니다
    private val FALLBACK_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
    )

    private const val POS_STYLE =
        "품사를 괄호 안에 먼저 쓰고(예: (명), (동), (형), (부)), 뜻은 최대 2개까지 쉼표로 구분해."

    /** 예문 난이도 규칙 */
    private fun levelRule(level: String): String = when (level) {
        "high" -> "초등학교 4~6학년 수준으로, 5~9단어의 짧은 문장을 써. 일상에서 자주 쓰는 쉬운 단어로 쓰고, 단어의 뜻이 문장에서 분명히 드러나게 해."
        "mid" -> "중학생 수준으로, 7~12단어의 문장을 써."
        else -> "초등학교 1~3학년 수준으로, 3~6단어의 아주 짧고 쉬운 문장을 써. " +
            "가족, 학교, 음식, 동물, 놀이처럼 아이에게 친숙한 일상 소재만 쓰고, 현재형 위주로 써."
    }

    /**
     * 여러 단어의 뜻과 예문을 요청 1회로 받아옵니다. 결과 키는 소문자 단어.
     * items = (영단어, 이미 정해진 뜻 또는 빈 문자열)
     */
    suspend fun entries(
        apiKey: String, preferredModel: String, level: String, items: List<Pair<String, String>>
    ): Map<String, Entry> {
        val list = items.map { it.first.trim() to it.second.trim() }.filter { it.first.isNotEmpty() }
        if (list.isEmpty()) return emptyMap()
        val input = JSONArray()
        list.forEach { (en, ko) -> input.put(JSONObject().put("en", en).put("ko", ko)) }
        val prompt = "너는 한국 초등학생용 영어 단어장을 만드는 선생님이야. 아래 목록의 단어마다 뜻과 예문을 만들어줘.\n" +
            "목록 형식: [{\"en\": 단어, \"ko\": 이미 정해진 뜻(없으면 빈 문자열)}]\n" +
            "각 단어마다:\n" +
            "- ko: 이미 뜻이 있으면 그대로 두고, 없으면 가장 대표적인 한국어 뜻을 써. $POS_STYLE\n" +
            "- ex: 그 뜻으로 단어를 쓴 영어 예문 1개. 단어는 입력한 형태 그대로(복수형, 과거형 등으로 바꾸지 마) 문장에 꼭 포함해. " +
            "${levelRule(level)} 문장 속에는 쉬운 단어만 쓰고, 어려운 단어와 사람 이름은 쓰지 마.\n" +
            "- exKo: ex의 자연스러운 한국어 해석.\n" +
            "반드시 JSON 객체 하나로만 답해. 키는 입력한 단어 그대로, 값은 {\"ko\": ..., \"ex\": ..., \"exKo\": ...}. " +
            "예: {\"apple\": {\"ko\": \"(명) 사과\", \"ex\": \"I eat an apple.\", \"exKo\": \"나는 사과를 먹어요.\"}}\n" +
            "목록: $input"
        val text = stripFences(generate(apiKey, preferredModel, prompt, json = true))
        val out = mutableMapOf<String, Entry>()
        try {
            val obj = JSONObject(text)
            obj.keys().forEach { k ->
                val v = obj.opt(k)
                if (v is JSONObject) {
                    out[k.trim().lowercase()] = Entry(v.str("ko"), v.str("ex"), v.str("exKo"))
                } else if (v is String) {
                    out[k.trim().lowercase()] = Entry(v.replace("*", "").trim(), "", "")
                }
            }
        } catch (e: Exception) {
            throw Exception("응답을 해석하지 못했어요")
        }
        return out
    }

    private fun scanPrompt(level: String) =
        "이 사진은 영어 단어 프린트물(단어장 또는 철자 시험지)이야. 인쇄된 글자와 손글씨를 모두 읽어서, " +
            "위에서 아래 순서대로 단어 목록을 JSON 배열로만 답해. " +
            "각 항목 형식: {\"en\": 영단어, \"ko\": 한국어 뜻, \"guess\": true/false, \"child\": 문자열, \"wrong\": true/false, " +
            "\"ex\": 영어 예문, \"exKo\": 예문의 한국어 해석}\n" +
            "규칙:\n" +
            "1) 영어와 뜻이 모두 인쇄돼 있으면 보이는 그대로 en, ko에 넣고 guess=false, child=\"\", wrong=false.\n" +
            "2) 영어 단어만 있으면 en은 그대로 쓰고, ko는 가장 대표적인 한국어 뜻을 채워. " +
            "$POS_STYLE guess=false.\n" +
            "3) 한국어 뜻만 있고 영어 칸이 비어 있거나 아이가 손글씨로 영어를 쓴 철자 시험지라면, " +
            "뜻과 힌트(첫 글자, 글자 수, 품사)에 맞는 올바른 영어 철자를 en에 넣고 guess=true로 해. " +
            "아이가 손글씨로 쓴 답이 있으면 읽은 그대로 child에 넣고, 정답 en과 다르면 wrong=true, 같으면 false. " +
            "아이가 쓴 답이 없으면 child=\"\", wrong=false.\n" +
            "4) 번호, 제목, 이름, 날짜처럼 단어가 아닌 글자는 넣지 마. 읽을 수 없는 항목은 건너뛰어.\n" +
            "5) 영어 단어는 프린트물에 적힌 그대로 써.\n" +
            "6) 모든 항목에 예문도 넣어줘. ex는 en 단어를 변형하지 않고 그대로 포함한 영어 문장 1개로, ko의 뜻으로 써. " +
            "${levelRule(level)} 쉬운 단어만 쓰고 어려운 단어와 사람 이름은 쓰지 마. exKo는 ex의 자연스러운 한국어 해석.\n" +
            "7) 사진이 옆으로 누워 있거나 기울어져 있어도 글자를 읽어. 두 페이지가 함께 찍혀 있으면 번호 순서대로 모든 단어를 넣어.\n" +
            "8) 번호가 붙은 큰 글씨의 표제어만 en에 넣어. 그 아래에 작게 붙은 발음기호([...]), 인쇄된 영어 예문과 해석, " +
            "파생어(예: coppery, faith)는 단어 항목으로 넣지 마. 인쇄된 예문은 무시하고 6)대로 새로 만들어."

    /** 프린트물 사진 한 장을 요청 1회로 단어 목록(뜻·예문 포함)으로 바꿉니다. */
    suspend fun scanSheet(apiKey: String, preferredModel: String, jpeg: ByteArray, level: String): List<ScanRow> {
        val text = stripFences(generate(apiKey, preferredModel, scanPrompt(level), json = true, image = jpeg))
        val arr: JSONArray = try {
            if (text.startsWith("[")) JSONArray(text) else {
                val o = JSONObject(text)
                var found: JSONArray? = null
                o.keys().forEach { k -> if (found == null) found = o.optJSONArray(k) }
                found ?: throw Exception("no array")
            }
        } catch (e: Exception) {
            salvage(text) ?: throw Exception("응답을 해석하지 못했어요 (${text.take(80)})")
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val en = o.str("en")
            if (en.isEmpty()) null
            else ScanRow(
                en, o.str("ko"), o.optBoolean("guess", false), o.str("child"),
                o.optBoolean("wrong", false), o.str("ex"), o.str("exKo")
            )
        }
    }

    // JSON이 중간에 끊겨도 온전한 항목들은 건져 냅니다
    private fun salvage(text: String): JSONArray? {
        val arr = JSONArray()
        Regex("\\{[^{}]*\\}").findAll(text).forEach { m ->
            try {
                arr.put(JSONObject(m.value))
            } catch (_: Exception) {
            }
        }
        return if (arr.length() > 0) arr else null
    }

    private fun errorDetail(conn: HttpURLConnection): String = try {
        val body = conn.errorStream?.bufferedReader()?.readText().orEmpty()
        val msg = JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        if (msg.isBlank()) "" else " " + msg.take(120)
    } catch (_: Exception) {
        ""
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
            var attempt = 0
            while (attempt < 2) {
                attempt++
                val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
                    .openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-goog-api-key", apiKey)
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 120_000
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray()) }

                    val code = conn.responseCode
                    if (code == 404) {
                        lastError = "모델 이름($m)을 찾을 수 없어요"
                        break
                    }
                    if (code == 429) {
                        lastError = "무료 사용량을 초과했어요 (429)"
                        break
                    }
                    if (code in 500..599) {
                        lastError = "AI 서버가 바빠요 ($code)${errorDetail(conn)}"
                        if (attempt < 2) {
                            delay(1500)
                            continue
                        } else break
                    }
                    if (code !in 200..299) {
                        throw Exception("요청이 거절됐어요 ($code)${errorDetail(conn)}")
                    }
                    val text = conn.inputStream.bufferedReader().readText()
                    val root = JSONObject(text)
                    val cands = root.optJSONArray("candidates")
                    if (cands == null || cands.length() == 0) {
                        val why = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
                        throw Exception("AI가 답을 주지 않았어요" + if (why.isNotEmpty()) " ($why)" else "")
                    }
                    val rp = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
                    val out = buildString {
                        if (rp != null) for (i in 0 until rp.length()) append(rp.getJSONObject(i).optString("text"))
                    }.trim()
                    if (out.isEmpty()) throw Exception("빈 응답이 왔어요")
                    return@withContext out
                } catch (e: java.io.IOException) {
                    lastError = "네트워크가 느리거나 끊겼어요"
                    if (attempt >= 2) break
                } finally {
                    conn.disconnect()
                }
            }
        }
        throw Exception(lastError)
    }
}
