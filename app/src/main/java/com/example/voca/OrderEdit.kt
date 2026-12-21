package com.example.voca

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 순서 편집 화면: ☰ 를 끌어서 순서를 바꾸고, ⤒ ⤓ 로 맨 위/맨 아래로 보냅니다.
 * 완료(또는 뒤로가기)를 누르면 바뀐 id 순서를 돌려줍니다.
 */
@Composable
fun OrderEditScreen(initial: List<Word>, onDone: (List<Long>) -> Unit) {
    var order by remember { mutableStateOf(initial) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    BackHandler { onDone(order.map { it.id }) }

    // 끌고 있는 카드의 중심이 다른 카드 위로 넘어가면 서로 자리를 바꿈
    fun updateSwap() {
        val id = draggingId ?: return
        val info = listState.layoutInfo.visibleItemsInfo
        val cur = info.firstOrNull { it.key == id } ?: return
        val center = cur.offset + cur.size / 2f + dragOffset
        val target = info.firstOrNull {
            it.key != id && center >= it.offset && center <= it.offset + it.size
        } ?: return
        val from = order.indexOfFirst { it.id == id }
        val to = order.indexOfFirst { it.id == target.key }
        if (from < 0 || to < 0) return
        order = order.toMutableList().apply { add(to, removeAt(from)) }
        // 카드가 손가락 아래에 그대로 있도록 보정
        dragOffset += if (to > from) -target.size.toFloat() else target.size.toFloat()
    }

    // 화면 위/아래 끝으로 끌면 목록이 자동으로 스크롤
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        while (true) {
            val id = draggingId ?: break
            val info = listState.layoutInfo
            val cur = info.visibleItemsInfo.firstOrNull { it.key == id }
            if (cur != null) {
                val center = cur.offset + cur.size / 2f + dragOffset
                val zone = 90f
                val delta = when {
                    center < info.viewportStartOffset + zone -> -20f
                    center > info.viewportEndOffset - zone -> 20f
                    else -> 0f
                }
                if (delta != 0f) {
                    val used = listState.dispatchRawDelta(delta)
                    dragOffset += used
                    updateSwap()
                }
            }
            delay(16)
        }
    }

    Centered(720.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "순서 편집", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { onDone(order.map { it.id }) }) { Text("완료") }
        }
        Text("☰ 를 끌어서 순서를 바꿔요. ⤒ 는 맨 위로, ⤓ 는 맨 아래로 보내요.", fontSize = 12.sp)

        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            items(order, key = { it.id }) { w ->
                val isDragging = draggingId == w.id
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragging) dragOffset else 0f },
                    elevation = CardDefaults.cardElevation(defaultElevation = if (isDragging) 10.dp else 1.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isDragging) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .pointerInput(w.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggingId = w.id
                                            dragOffset = 0f
                                        },
                                        onDragEnd = {
                                            draggingId = null
                                            dragOffset = 0f
                                        },
                                        onDragCancel = {
                                            draggingId = null
                                            dragOffset = 0f
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragOffset += amount.y
                                            updateSwap()
                                        }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) { Text("☰", fontSize = 26.sp) }

                        Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(w.en, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(
                                if (w.ko.isNotBlank()) w.ko else "뜻 없음",
                                fontSize = 13.sp, maxLines = 1
                            )
                        }
                        TextButton(
                            onClick = {
                                order = listOf(w) + order.filter { it.id != w.id }
                                scope.launch { listState.animateScrollToItem(0) }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) { Text("⤒", fontSize = 22.sp) }
                        TextButton(
                            onClick = {
                                order = order.filter { it.id != w.id } + w
                                scope.launch { listState.animateScrollToItem(order.size - 1) }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) { Text("⤓", fontSize = 22.sp) }
                    }
                }
            }
        }
    }
}
