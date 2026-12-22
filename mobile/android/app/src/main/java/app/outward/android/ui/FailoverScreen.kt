package app.outward.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.outward.core.ProfileCollection
import kotlinx.coroutines.delay

@Composable
fun FailoverScreen(collection: ProfileCollection, busy: Boolean, onSave: (Boolean, List<String>) -> Unit) {
    val w = LocalWords.current
    val profiles = remember(collection) { collection.profiles.filterNot { it.id == collection.selectedId }.associateBy { it.id } }
    var enabled by rememberSaveable { mutableStateOf(collection.failoverEnabled) }
    var order by rememberSaveable { mutableStateOf<List<String>>((collection.backupIds + profiles.keys).distinct()) }
    var checked by rememberSaveable { mutableStateOf<List<String>>(collection.backupIds) }
    val list = rememberLazyListState()
    var dragging by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableFloatStateOf(0f) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = MaterialTheme.colorScheme.primary
    // The header is item zero. All other lazy keys are stable profile IDs.
    val gap by remember { derivedStateOf {
        if (dragging == null) -1 else list.layoutInfo.visibleItemsInfo.firstOrNull {
            it.index > 0 && finger < it.offset + it.size / 2f
        }?.let { it.index - 1 } ?: list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    } }
    fun move(id: String, target: Int): Boolean {
        if (target !in order.indices || id !in order) return false
        order = ArrayList(order).apply { remove(id); add(target, id) }
        return true
    }
    LaunchedEffect(dragging) {
        while (dragging != null) {
            val height = list.layoutInfo.viewportSize.height
            val margin = (height / 7f).coerceAtMost(144f)
            val step = when {
                finger < margin -> -margin / 6
                finger > height - margin -> margin / 6
                else -> 0f
            }
            if (step != 0f) list.scrollBy(step)
            delay(24)
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().testTag("backup-list")
            .drawWithContent {
                drawContent()
                val info = list.layoutInfo
                val first = info.visibleItemsInfo.firstOrNull() ?: return@drawWithContent
                val last = info.visibleItemsInfo.last()
                val top = first.index - first.offset.toFloat() / first.size
                val bottom = last.index + (size.height - last.offset) / last.size
                if (list.canScrollBackward || list.canScrollForward) {
                    val unit = size.height / info.totalItemsCount
                    drawRect(muted, Offset(size.width - 6.dp.toPx(), top * unit), Size(3.dp.toPx(), (bottom - top) * unit))
                }
            }
            .pointerInput(busy) {
                if (busy) return@pointerInput
                // Own the gesture on the list so scrolling the original row off screen cannot cancel it.
                awaitEachGesture {
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    if (down.position.x !in (size.width - 68.dp.toPx())..(size.width - 16.dp.toPx())) return@awaitEachGesture
                    val row = list.layoutInfo.visibleItemsInfo.firstOrNull {
                        it.index > 0 && down.position.y >= it.offset && down.position.y < it.offset + it.size
                    } ?: return@awaitEachGesture
                    val id = row.key as String
                    down.consume()
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                                ?.takeIf { it.id == down.id && !it.isConsumed } ?: break
                            change.consume()
                            finger = change.position.y
                            if (!change.pressed) {
                                if (dragging == id) move(id, if (gap > order.indexOf(id)) gap - 1 else gap)
                                break
                            }
                            if (kotlin.math.abs(finger - down.position.y) > viewConfiguration.touchSlop) dragging = id
                        }
                    } finally { dragging = null }
                }
            }) {
            item {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Grouped {
                        Row(Modifier.fillMaxWidth().toggleable(enabled, enabled = !busy && profiles.isNotEmpty(),
                            role = Role.Switch, onValueChange = { enabled = it }).testTag("backup-toggle")
                            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(w.t("Автосмена профиля", "Switch automatically"), Modifier.weight(1f))
                            Switch(checked = enabled, onCheckedChange = null, enabled = profiles.isNotEmpty())
                        }
                    }
                    Text(if (profiles.isEmpty()) w.t("Добавьте ещё один профиль для резерва.", "Add another profile to use as a backup.")
                        else w.t("При обрыве VPN перепроверит связь и попробует отмеченные профили сверху вниз. Перетащите строки за ручку справа.", "If the connection drops, VPN checks it again and tries selected profiles from top to bottom. Drag the handles on the right to reorder."),
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                    if (profiles.isNotEmpty()) Text(w.t("Выбрано ${checked.size} из ${order.size}", "${checked.size} of ${order.size} selected"),
                        style = MaterialTheme.typography.labelLarge)
                }
            }
            itemsIndexed(order, key = { _, id -> id }) { index, id ->
                val profile = profiles.getValue(id)
                val selected = id in checked
                val top = if (index == 0) 14.dp else 0.dp
                val bottom = if (index == order.lastIndex) 14.dp else 0.dp
                val bg = if (dragging == id) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.surface
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    .background(bg, RoundedCornerShape(top, top, bottom, bottom))
                    .drawWithContent {
                        drawContent()
                        if (gap == index || (gap == order.size && index == order.lastIndex)) {
                            val y = if (gap == index) 1.dp.toPx() else size.height - 1.dp.toPx()
                            drawLine(line, Offset(0f, y), Offset(size.width, y), 2.dp.toPx())
                        }
                    }, verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 64.dp).testTag("backup-$id")
                        .semantics { customActions = buildList {
                            if (index > 0) add(CustomAccessibilityAction(w.t("Выше", "Move up")) { move(id, index - 1) })
                            if (index < order.lastIndex) add(CustomAccessibilityAction(w.t("Ниже", "Move down")) { move(id, index + 1) })
                        } }
                        .toggleable(selected, enabled = !busy, role = Role.Checkbox) {
                            checked = if (it) checked + id else checked - id
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(selected, onCheckedChange = null)
                        CountryFlag(profile.countryCode)
                        Text(profile.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(48.dp).testTag("grip-$id"), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.DragIndicator, null, tint = muted)
                    }
                }
            }
        }
        if (profiles.isNotEmpty()) Button(onClick = { onSave(enabled, order.filter { it in checked }) },
            enabled = !busy && dragging == null && (!enabled || checked.isNotEmpty()),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("backup-save")) {
            Text(w.t("Сохранить", "Save"))
        }
    }
}
