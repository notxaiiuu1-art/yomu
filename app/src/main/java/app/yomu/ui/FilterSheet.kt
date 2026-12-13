package app.yomu.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/**
 * The source's own filters (genres, status, sort order …) as a bottom sheet. The filter
 * objects are changed in place; [onApply] then searches with them.
 */
@Composable
fun FilterSheet(filters: FilterList, onApply: () -> Unit, onReset: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Filter objects aren't observable; bumping this redraws after each change.
    var version by remember { mutableIntStateOf(0) }
    val changed: () -> Unit = { version++ }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onReset, modifier = Modifier.weight(1f)) { Text("Zurücksetzen") }
                Button(onClick = onApply, modifier = Modifier.weight(1f)) { Text("Filtern") }
            }
            if (filters.isEmpty()) {
                Text("Diese Quelle hat keine Filter.", modifier = Modifier.padding(16.dp))
            }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            ) {
                // Read so the whole list redraws on change.
                if (version >= 0) filters.forEach { FilterItem(it, changed) }
            }
        }
    }
}

@Composable
private fun FilterItem(f: Filter<*>, changed: () -> Unit) {
    when (f) {
        is Filter.Header -> Text(
            f.name,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp),
        )
        is Filter.Separator -> HorizontalDivider(Modifier.padding(vertical = 8.dp))
        is Filter.CheckBox -> Row(
            Modifier.fillMaxWidth().clickable { f.state = !f.state; changed() }.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = f.state, onCheckedChange = { f.state = it; changed() })
            Text(f.name)
        }
        is Filter.TriState -> Row(
            Modifier.fillMaxWidth().clickable { f.state = (f.state + 1) % 3; changed() }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when (f.state) {
                    Filter.TriState.STATE_INCLUDE -> "✅"
                    Filter.TriState.STATE_EXCLUDE -> "⛔"
                    else -> "⬜"
                },
                modifier = Modifier.padding(end = 12.dp),
            )
            Text(f.name)
        }
        is Filter.Text -> OutlinedTextField(
            value = f.state,
            onValueChange = { f.state = it; changed() },
            label = { Text(f.name) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        is Filter.Select<*> -> Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(f.name, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                f.values.forEachIndexed { i, v ->
                    FilterChip(selected = f.state == i, onClick = { f.state = i; changed() }, label = { Text(v.toString()) })
                }
            }
        }
        is Filter.Sort -> Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(f.name, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                f.values.forEachIndexed { i, v ->
                    val sel = f.state?.index == i
                    val asc = f.state?.ascending ?: false
                    FilterChip(
                        selected = sel,
                        onClick = {
                            // Tap again to flip the direction.
                            f.state = Filter.Sort.Selection(i, if (sel) !asc else asc)
                            changed()
                        },
                        label = { Text(if (sel) "$v ${if (asc) "↑" else "↓"}" else v) },
                    )
                }
            }
        }
        is Filter.Group<*> -> GroupItem(f, changed)
        else -> Unit
    }
}

@Composable
private fun GroupItem(g: Filter.Group<*>, changed: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val children = g.state.filterIsInstance<Filter<*>>()
    val active = children.count {
        (it is Filter.CheckBox && it.state) || (it is Filter.TriState && !it.isIgnored())
    }
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(g.name + if (active > 0) " ($active)" else "", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(if (open) "▲" else "▼")
    }
    if (open) {
        // Genre lists are long: compact chips instead of one row each.
        val simple = children.all { it is Filter.CheckBox || it is Filter.TriState }
        if (simple) {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                children.forEach { c ->
                    when (c) {
                        is Filter.CheckBox -> FilterChip(
                            selected = c.state,
                            onClick = { c.state = !c.state; changed() },
                            label = { Text(c.name) },
                        )
                        is Filter.TriState -> FilterChip(
                            selected = !c.isIgnored(),
                            onClick = { c.state = (c.state + 1) % 3; changed() },
                            label = { Text((if (c.isExcluded()) "⛔ " else "") + c.name) },
                        )
                        else -> Unit
                    }
                }
            }
        } else {
            Column(Modifier.padding(start = 8.dp)) { children.forEach { FilterItem(it, changed) } }
        }
    }
}
