package com.lingshou.ai

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 只允许选项选择；搜索框仅过滤选项，不能将任意文字保存为模型名。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelDropdown(label: String, selected: String, entries: List<Pair<String, String>>, enabled: Boolean = true,
    searchable: Boolean = false, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(entries, enabled) { if (!enabled) expanded = false }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = {
        if (enabled && entries.isNotEmpty()) { expanded = !expanded; query = "" }
    }) {
        OutlinedTextField(value = entries.firstOrNull { it.first == selected }?.second.orEmpty(), onValueChange = {},
            readOnly = true, enabled = enabled, singleLine = true, label = { Text(label) },
            placeholder = { Text(if (entries.isEmpty()) "填写 Key 后获取列表" else "请选择") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) }, modifier = Modifier.menuAnchor().fillMaxWidth())
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (searchable && entries.size > 8) OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text("筛选模型") }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
            val filtered = entries.filter { it.second.contains(query, ignoreCase = true) }
            filtered.take(80).forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; query = ""; onSelect(id) })
            }
            if (filtered.isEmpty()) Text("没有匹配的模型", modifier = Modifier.padding(16.dp))
            if (filtered.size > 80) Text("共 ${filtered.size} 个，输入关键字继续筛选", modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
