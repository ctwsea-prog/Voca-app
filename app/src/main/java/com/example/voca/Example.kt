package com.example.voca

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

// 예문 속에서 단어를 찾는 규칙 (앞뒤에 알파벳이 붙어 있지 않은 경우만, 대소문자 무시)
fun wordRegex(en: String) =
    Regex("(?<![A-Za-z])" + Regex.escape(en.trim()) + "(?![A-Za-z])", RegexOption.IGNORE_CASE)

fun containsWord(ex: String, en: String): Boolean =
    en.isNotBlank() && ex.isNotBlank() && wordRegex(en).containsMatchIn(ex)

/** 예문의 단어를 ____ 로 가린 문장 */
fun blankOut(ex: String, en: String): String = wordRegex(en).replaceFirst(ex, "_____")

/** 예문 속 단어를 굵고 눈에 띄게 표시 */
@Composable
fun highlighted(ex: String, en: String): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val m = if (en.isBlank()) null else wordRegex(en).find(ex)
    return buildAnnotatedString {
        if (m == null) {
            append(ex)
        } else {
            append(ex.substring(0, m.range.first))
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = color)) {
                append(ex.substring(m.range))
            }
            append(ex.substring(m.range.last + 1))
        }
    }
}
