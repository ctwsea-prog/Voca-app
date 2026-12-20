package com.example.voca

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

enum class TestMode { BOTH, SPELL, MEANING, DICTATION, CLOZE }

private enum class Step { SPELL, SPELL_FB, MEANING, MEANING_FB }
private enum class Phase { SETUP, RUN, RESULT, ANSWERS }

data class QResult(
    val word: Word,
    val spellAsked: Boolean,
    val spellOk: Boolean,
    val typed: String,
    val meaningAsked: Boolean,
    val meaningOk: Boolean,
    val picked: String,
    val clozeAsked: Boolean = false,
    val clozeOk: Boolean = false,
    val clozeAnswer: String = ""
) {
    val allOk: Boolean
        get() = (!spellAsked || spellOk) && (!meaningAsked || meaningOk) && (!clozeAsked || clozeOk)
}

private val GREEN = Color(0xFF2E7D32)

private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

// "color/colour", "a, b"처럼 여러 표기가 적혀 있으면 어느 쪽이든 정답으로 인정
private fun spellingOk(typed: String, answer: String): Boolean {
    val t = norm(typed)
    if (t.isEmpty()) return false
    val accepted = (listOf(answer) + answer.split('/', ',')).map { norm(it) }.filter { it.isNotEmpty() }
    return t in accepted
}

// 같은 품사 표시 (명)/(동)... 가 붙은 뜻을 우선해서 오답 보기 4개를 뽑아요
private fun makeOptions(correct: String, pool: List<String>): List<String> {
    val pos = Regex("^\\([^)]*\\)").find(correct)?.value
    val others = pool.filter { it != correct && it.isNotBlank() }.distinct().shuffled()
    val same = if (pos != null) others.filter { it.startsWith(pos) } else emptyList()
    val rest = others.filter { it !in same }
    return ((same + rest).take(4) + correct).shuffled()
}

private fun makeWordOptions(correct: String, pool: List<String>): List<String> {
    val others = pool.filter { !it.equals(correct, ignoreCase = true) && it.isNotBlank() }
        .distinct().shuffled().take(4)
    return (others + correct).shuffled()
}

@Composable
private fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}

@Composable
fun TestScreen(repo: Repo, pron: Pronouncer, store: AudioStore, date: String, onExit: () -> Unit) {
    val words = repo.books.find { it.date == date }?.words ?: emptyList()
    val pool = remember { repo.allMeanings() }
    val enPool = remember { repo.books.flatMap { b -> b.words.map { it.en } }.distinct() }

    var phase by remember { mutableStateOf(Phase.SETUP) }
    var mode by remember { mutableStateOf(TestMode.BOTH) }
    var limit by remember { mutableIntStateOf(0) }          // 0 = 전체
    var onlyWrong by remember { mutableStateOf(false) }
    var shuffle by remember { mutableStateOf(true) }
    var clozeTyping by remember { mutableStateOf(false) }
    var questions by remember { mutableStateOf<List<Word>>(emptyList()) }
    var runId by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<QResult>>(emptyList()) }

    BackHandler(enabled = phase == Phase.RUN) { phase = Phase.SETUP }

    fun eligible(src: List<Word>, m: TestMode): List<Word> = src.filter { w ->
        when (m) {
            TestMode.SPELL -> w.en.isNotBlank()
            TestMode.MEANING -> w.en.isNotBlank() && w.ko.isNotBlank() && pool.size >= 2
            TestMode.BOTH, TestMode.DICTATION -> w.en.isNotBlank()
            TestMode.CLOZE -> containsWord(w.ex, w.en)
        }
    }

    fun start(src: List<Word>) {
        var q = eligible(src, mode)
        if (shuffle) q = q.shuffled()
        if (limit > 0) q = q.take(limit)
        if (q.isEmpty()) return
        questions = q
        runId++
        phase = Phase.RUN
    }

    when (phase) {
        Phase.SETUP -> Centered(560.dp) {
            TextButton(onClick = onExit) { Text("← 돌아가기") }
            Text("📝 테스트", fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(date, fontSize = 14.sp)

            Text("테스트 방식", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Choice("듣고 쓰기 + 뜻 고르기", mode == TestMode.BOTH, Modifier.fillMaxWidth()) { mode = TestMode.BOTH }
            Choice("듣고 영어 철자만 쓰기", mode == TestMode.SPELL, Modifier.fillMaxWidth()) { mode = TestMode.SPELL }
            Choice("뜻 5지선다만", mode == TestMode.MEANING, Modifier.fillMaxWidth()) { mode = TestMode.MEANING }
            Choice("🎧 연습장 받아쓰기 (발음만 듣기)", mode == TestMode.DICTATION, Modifier.fillMaxWidth()) {
                mode = TestMode.DICTATION
            }
            if (mode == TestMode.DICTATION) {
                Text(
                    "영어 발음만 나와요. 연습장에 쓰고 '다음'을 누르면 다음 단어가 나오고, 끝나면 정답을 한꺼번에 확인해요.",
                    fontSize = 12.sp
                )
            }
            Choice("💬 예문 빈칸 채우기", mode == TestMode.CLOZE, Modifier.fillMaxWidth()) {
                mode = TestMode.CLOZE
            }
            if (mode == TestMode.CLOZE) {
                Text("예문의 빈칸에 알맞은 단어를 넣어요. 예문이 있는 단어만 나와요.", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("보기에서 고르기", !clozeTyping, Modifier.weight(1f)) { clozeTyping = false }
                    Choice("직접 쓰기", clozeTyping, Modifier.weight(1f)) { clozeTyping = true }
                }
            }

            Text("문제 수", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("10문제", limit == 10, Modifier.weight(1f)) { limit = 10 }
                Choice("20문제", limit == 20, Modifier.weight(1f)) { limit = 20 }
                Choice("전체", limit == 0, Modifier.weight(1f)) { limit = 0 }
            }

            if (words.any { it.wrong }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = onlyWrong, onCheckedChange = { onlyWrong = it })
                    Text("✗오답 표시된 단어만", fontSize = 15.sp)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = shuffle, onCheckedChange = { shuffle = it })
                Text("순서 섞기", fontSize = 15.sp)
            }

            val src = if (onlyWrong) words.filter { it.wrong } else words
            val avail = eligible(src, mode).size
            val n = if (limit > 0) minOf(avail, limit) else avail
            Spacer(Modifier.weight(1f))
            if (mode == TestMode.MEANING && avail < src.size) {
                Text("뜻이 없는 단어는 뜻 문제에서 빠져요.", fontSize = 12.sp)
            }
            if (mode == TestMode.CLOZE && avail < src.size) {
                Text("예문이 없는 단어는 빈칸 문제에서 빠져요. (단어집의 ✨로 예문을 채울 수 있어요)", fontSize = 12.sp)
            }
            Button(
                enabled = n > 0,
                onClick = { start(src) },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text(if (n > 0) "${n}문제 시작" else "문제로 낼 단어가 없어요", fontSize = 17.sp) }
        }

        Phase.RUN -> key(runId) {
            if (mode == TestMode.DICTATION) {
                DictationRunning(
                    questions = questions, pron = pron, store = store,
                    onFinish = { phase = Phase.ANSWERS },
                    onQuit = { phase = Phase.SETUP }
                )
            } else if (mode == TestMode.CLOZE) {
                ClozeRunning(
                    questions = questions, typing = clozeTyping, enPool = enPool, pron = pron,
                    onFinish = { r ->
                        results = r
                        repo.markWrong(date, r.associate { it.word.id to !it.allOk })
                        phase = Phase.RESULT
                    },
                    onQuit = { phase = Phase.SETUP }
                )
            } else TestRunning(
                questions = questions, mode = mode, pool = pool, pron = pron, store = store,
                onFinish = { r ->
                    results = r
                    repo.markWrong(date, r.associate { it.word.id to !it.allOk })
                    phase = Phase.RESULT
                },
                onQuit = { phase = Phase.SETUP }
            )
        }

        Phase.RESULT -> TestResult(
            results = results,
            onRetryWrong = { ws ->
                questions = ws.shuffled()
                runId++
                phase = Phase.RUN
            },
            onSetup = { phase = Phase.SETUP },
            onExit = onExit
        )

        Phase.ANSWERS -> DictationAnswers(
            questions = questions, pron = pron, store = store,
            onSetup = { phase = Phase.SETUP },
            onExit = onExit
        )
    }
}

@Composable
private fun TestRunning(
    questions: List<Word>,
    mode: TestMode,
    pool: List<String>,
    pron: Pronouncer,
    store: AudioStore,
    onFinish: (List<QResult>) -> Unit,
    onQuit: () -> Unit
) {
    var idx by remember { mutableIntStateOf(0) }
    val results = remember { mutableStateListOf<QResult>() }
    val w = questions[idx]
    val opts = remember(idx) { if (w.ko.isBlank()) emptyList() else makeOptions(w.ko, pool) }

    val spellAsked = mode != TestMode.MEANING
    val meaningAsked = mode != TestMode.SPELL && w.ko.isNotBlank() && opts.size >= 2
    val isLast = idx + 1 >= questions.size

    var step by remember(idx) { mutableStateOf(if (spellAsked) Step.SPELL else Step.MEANING) }
    var typed by remember(idx) { mutableStateOf("") }
    var spellOk by remember(idx) { mutableStateOf(false) }
    var picked by remember(idx) { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    // 문제가 시작될 때 발음을 자동으로 들려줌
    LaunchedEffect(idx, step) {
        if (step == Step.SPELL || (step == Step.MEANING && !spellAsked)) pron.play(w.en)
    }
    LaunchedEffect(idx, step) {
        if (step == Step.SPELL) {
            delay(150)
            try { focus.requestFocus() } catch (_: Exception) {}
        }
    }

    fun finishWord(mOk: Boolean, mPicked: String) {
        results.add(QResult(w, spellAsked, spellOk, typed, meaningAsked, mOk, mPicked))
        if (isLast) onFinish(results.toList()) else idx++
    }

    fun checkSpelling() {
        if (step != Step.SPELL || typed.isBlank()) return
        spellOk = spellingOk(typed, w.en)
        step = Step.SPELL_FB
    }

    Centered(560.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onQuit) { Text("← 그만하기") }
            Spacer(Modifier.weight(1f))
            Text("${idx + 1} / ${questions.size}", fontSize = 16.sp)
        }
        LinearProgressIndicator(
            progress = { idx.toFloat() / questions.size },
            modifier = Modifier.fillMaxWidth()
        )

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            when (step) {
                Step.SPELL, Step.SPELL_FB -> {
                    Text("발음을 듣고 영어 철자를 써 보세요", fontSize = 16.sp)
                    Button(
                        onClick = { pron.play(w.en) },
                        modifier = Modifier.fillMaxWidth().height(72.dp)
                    ) { Text("🔊 다시 듣기", fontSize = 22.sp) }
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it },
                        enabled = step == Step.SPELL,
                        label = { Text("영어 철자") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrect = false,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { checkSpelling() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    )
                    if (step == Step.SPELL) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { spellOk = false; step = Step.SPELL_FB },
                                modifier = Modifier.weight(1f)
                            ) { Text("모르겠어요") }
                            Button(
                                onClick = { checkSpelling() },
                                enabled = typed.isNotBlank(),
                                modifier = Modifier.weight(1f)
                            ) { Text("확인") }
                        }
                    } else {
                        if (spellOk) {
                            Text("✓ 정답이에요!", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GREEN)
                        } else {
                            Text(
                                "✗ 틀렸어요", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                            Text("정답: ${w.en}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                if (meaningAsked) step = Step.MEANING else finishWord(false, "")
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) {
                            Text(
                                if (meaningAsked) "다음: 뜻 고르기" else if (isLast) "결과 보기" else "다음 문제",
                                fontSize = 16.sp
                            )
                        }
                    }
                }

                Step.MEANING, Step.MEANING_FB -> {
                    Text("뜻을 골라 보세요", fontSize = 16.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            w.en, fontSize = 32.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        val ipa = store.ipa(w.en)
                        if (ipa.isNotEmpty()) {
                            Text(
                                ipa, fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                        TextButton(onClick = { pron.play(w.en) }) { Text("🔊", fontSize = 24.sp) }
                    }
                    val marks = listOf("①", "②", "③", "④", "⑤")
                    val fb = step == Step.MEANING_FB
                    opts.forEachIndexed { i, o ->
                        val label = "${marks[i]}  $o"
                        val isCorrect = o == w.ko
                        if (fb && isCorrect) {
                            Button(
                                onClick = {},
                                colors = ButtonDefaults.buttonColors(containerColor = GREEN),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(label, fontSize = 16.sp) }
                        } else if (fb && o == picked) {
                            Button(
                                onClick = {},
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(label, fontSize = 16.sp) }
                        } else {
                            OutlinedButton(
                                onClick = { if (!fb) { picked = o; step = Step.MEANING_FB } },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(label, fontSize = 16.sp) }
                        }
                    }
                    if (fb) {
                        if (picked == w.ko) {
                            Text("✓ 정답이에요!", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GREEN)
                        } else {
                            Text(
                                "✗ 틀렸어요", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Button(
                            onClick = { finishWord(picked == w.ko, picked) },
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) { Text(if (isLast) "결과 보기" else "다음 문제", fontSize = 16.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TestResult(
    results: List<QResult>,
    onRetryWrong: (List<Word>) -> Unit,
    onSetup: () -> Unit,
    onExit: () -> Unit
) {
    val spellN = results.count { it.spellAsked }
    val spellOkN = results.count { it.spellAsked && it.spellOk }
    val meanN = results.count { it.meaningAsked }
    val meanOkN = results.count { it.meaningAsked && it.meaningOk }
    val clozeN = results.count { it.clozeAsked }
    val clozeOkN = results.count { it.clozeAsked && it.clozeOk }
    val wrong = results.filter { !it.allOk }

    Centered(560.dp) {
        Text("테스트 결과", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        if (spellN > 0) Text("✍ 철자  $spellOkN / $spellN", fontSize = 20.sp)
        if (meanN > 0) Text("📖 뜻  $meanOkN / $meanN", fontSize = 20.sp)
        if (clozeN > 0) Text("💬 빈칸  $clozeOkN / $clozeN", fontSize = 20.sp)
        Text(
            if (wrong.isEmpty()) "🎉 모두 맞혔어요!" else "틀린 단어 ${wrong.size}개 (단어집에 ✗오답으로 표시돼요)",
            fontSize = 14.sp
        )

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(wrong) { r ->
                val t = if (r.typed.isBlank()) "(모름)" else r.typed
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(r.word.en, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        if (r.word.ko.isNotBlank()) Text(r.word.ko, fontSize = 14.sp)
                        if (r.spellAsked && !r.spellOk) {
                            Text("내가 쓴 답: $t", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                        }
                        if (r.meaningAsked && !r.meaningOk) {
                            Text(
                                "내가 고른 뜻: ${r.picked}", fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (r.clozeAsked && !r.clozeOk) {
                            val a = if (r.clozeAnswer.isBlank()) "(모름)" else r.clozeAnswer
                            Text("빈칸에 쓴 답: $a", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                            if (r.word.ex.isNotBlank()) Text(r.word.ex, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (wrong.isNotEmpty()) {
            Button(
                onClick = { onRetryWrong(wrong.map { it.word }) },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) { Text("틀린 단어만 다시 테스트", fontSize = 16.sp) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onSetup, modifier = Modifier.weight(1f)) { Text("다시 설정") }
            OutlinedButton(onClick = onExit, modifier = Modifier.weight(1f)) { Text("단어집으로") }
        }
    }
}


@Composable
private fun DictationRunning(
    questions: List<Word>,
    pron: Pronouncer,
    store: AudioStore,
    onFinish: () -> Unit,
    onQuit: () -> Unit
) {
    val context = LocalContext.current
    val window = (context as Activity).window
    var idx by remember { mutableIntStateOf(0) }
    var touches by remember { mutableIntStateOf(0) }
    val w = questions[idx]
    var reveal by remember(idx) { mutableStateOf(false) }
    val isLast = idx + 1 >= questions.size

    // 받아쓰는 동안 화면이 꺼지지 않게 (20분 동안 아무것도 안 누르면 해제)
    DisposableEffect(Unit) {
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(touches) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        delay(20 * 60_000L)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    // 단어가 바뀔 때마다 발음 자동 재생
    LaunchedEffect(idx) { pron.play(w.en) }

    Centered(560.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onQuit) { Text("← 그만하기") }
            Spacer(Modifier.weight(1f))
            Text("${idx + 1} / ${questions.size}", fontSize = 16.sp)
        }
        LinearProgressIndicator(
            progress = { (idx + 1).toFloat() / questions.size },
            modifier = Modifier.fillMaxWidth()
        )

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(8.dp))
            Text("${idx + 1}번", fontSize = 48.sp, fontWeight = FontWeight.Bold)
            Text("발음을 듣고 연습장에 써 보세요", fontSize = 15.sp)
            Button(
                onClick = { touches++; pron.play(w.en) },
                modifier = Modifier.fillMaxWidth().height(96.dp)
            ) { Text("🔊 다시 듣기", fontSize = 26.sp) }

            if (reveal) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(w.en, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                        val ipa = store.ipa(w.en)
                        if (ipa.isNotEmpty()) {
                            Text(
                                ipa, fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (w.ko.isNotBlank()) Text(w.ko, fontSize = 16.sp)
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { touches++; reveal = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("정답 보기") }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { touches++; if (idx > 0) idx-- },
                enabled = idx > 0,
                modifier = Modifier.weight(1f).height(56.dp)
            ) { Text("← 이전", fontSize = 16.sp) }
            Button(
                onClick = { touches++; if (isLast) onFinish() else idx++ },
                modifier = Modifier.weight(2f).height(56.dp)
            ) { Text(if (isLast) "끝내기" else "다음 →", fontSize = 18.sp) }
        }
    }
}

@Composable
private fun DictationAnswers(
    questions: List<Word>,
    pron: Pronouncer,
    store: AudioStore,
    onSetup: () -> Unit,
    onExit: () -> Unit
) {
    Centered(560.dp) {
        Text("정답 확인", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("연습장에 쓴 답과 맞춰 보세요. (${questions.size}개)", fontSize = 14.sp)

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(questions.size) { i ->
                val w = questions[i]
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${i + 1}", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(32.dp)
                        )
                        Column(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(w.en, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                val ipa = store.ipa(w.en)
                                if (ipa.isNotEmpty()) {
                                    Text(
                                        ipa, fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 8.dp)
                                    )
                                }
                            }
                            if (w.ko.isNotBlank()) Text(w.ko, fontSize = 14.sp)
                        }
                        TextButton(onClick = { pron.play(w.en) }) { Text("🔊", fontSize = 20.sp) }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onSetup, modifier = Modifier.weight(1f)) { Text("다시 설정") }
            Button(onClick = onExit, modifier = Modifier.weight(1f)) { Text("단어집으로") }
        }
    }
}


@Composable
private fun ClozeRunning(
    questions: List<Word>,
    typing: Boolean,
    enPool: List<String>,
    pron: Pronouncer,
    onFinish: (List<QResult>) -> Unit,
    onQuit: () -> Unit
) {
    var idx by remember { mutableIntStateOf(0) }
    val results = remember { mutableStateListOf<QResult>() }
    val w = questions[idx]
    val isLast = idx + 1 >= questions.size
    val opts = remember(idx) { makeWordOptions(w.en, enPool) }

    var answered by remember(idx) { mutableStateOf(false) }
    var ok by remember(idx) { mutableStateOf(false) }
    var answer by remember(idx) { mutableStateOf("") }
    var typed by remember(idx) { mutableStateOf("") }
    var hint by remember(idx) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(idx) {
        if (typing) {
            delay(150)
            try { focus.requestFocus() } catch (_: Exception) {}
        }
    }

    fun submit(a: String, correct: Boolean) {
        answer = a
        ok = correct
        answered = true
    }

    Centered(560.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onQuit) { Text("← 그만하기") }
            Spacer(Modifier.weight(1f))
            Text("${idx + 1} / ${questions.size}", fontSize = 16.sp)
        }
        LinearProgressIndicator(
            progress = { idx.toFloat() / questions.size },
            modifier = Modifier.fillMaxWidth()
        )

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            Text("빈칸에 알맞은 단어는?", fontSize = 16.sp)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    if (answered) Text(highlighted(w.ex, w.en), fontSize = 24.sp)
                    else Text(blankOut(w.ex, w.en), fontSize = 24.sp)
                    if (w.exKo.isNotBlank()) {
                        Text(
                            w.exKo, fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }

            if (!answered) {
                if (hint) {
                    val h = buildString {
                        if (w.ko.isNotBlank()) append("뜻: ${w.ko}   ")
                        append("첫 글자: ${w.en.first()}")
                    }
                    Text("💡 $h", fontSize = 14.sp)
                } else {
                    TextButton(onClick = { hint = true }) { Text("💡 힌트 보기") }
                }

                if (typing) {
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it },
                        label = { Text("빈칸에 들어갈 단어") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrect = false,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            if (typed.isNotBlank()) submit(typed.trim(), spellingOk(typed, w.en))
                        }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { submit("", false) },
                            modifier = Modifier.weight(1f)
                        ) { Text("모르겠어요") }
                        Button(
                            onClick = { submit(typed.trim(), spellingOk(typed, w.en)) },
                            enabled = typed.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) { Text("확인") }
                    }
                } else {
                    val marks = listOf("①", "②", "③", "④", "⑤")
                    opts.forEachIndexed { i, o ->
                        OutlinedButton(
                            onClick = { submit(o, o.equals(w.en, ignoreCase = true)) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("${marks[i]}  $o", fontSize = 18.sp) }
                    }
                }
            } else {
                if (ok) {
                    Text("✓ 정답이에요!", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GREEN)
                } else {
                    Text(
                        "✗ 틀렸어요", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text("정답: ${w.en}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { pron.playSentence(w.ex) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("🔊 문장 듣기") }
                Button(
                    onClick = {
                        results.add(
                            QResult(w, false, false, "", false, false, "", true, ok, answer)
                        )
                        if (isLast) onFinish(results.toList()) else idx++
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) { Text(if (isLast) "결과 보기" else "다음 문제", fontSize = 16.sp) }
            }
        }
    }
}
