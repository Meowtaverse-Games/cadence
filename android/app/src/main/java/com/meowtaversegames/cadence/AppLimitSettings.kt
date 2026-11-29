package com.meowtaversegames.cadence

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun AppLimitChoices(label: String, current: Int?, onSelect: (Int?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("$label — 使う時間の区切り") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            (listOf<Int?>(null) + APP_LIMIT_MINUTES).forEach { minutes ->
                TextButton(onClick = { onSelect(minutes); onDismiss() }) {
                    Text("${if (minutes == current) "✓ " else ""}${minutes?.let { "$it 分" } ?: "区切らない"}")
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } })
}

@Composable
fun AppLimitSettings(limits: Map<String, Int>, failed: Boolean, apps: List<AppEntry>, protected: Set<String>,
    onSave: (String, Int?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<String, String>?>(null) }
    Text("使う時間の区切り", style = MaterialTheme.typography.titleLarge)
    if (failed) Text(APP_LIMIT_READ_ERROR)
    limits.forEach { (name, minutes) ->
        val label = apps.firstOrNull { it.packageName == name }?.label ?: name
        Column(Modifier.padding(vertical = 4.dp)) {
            Text("$label · $minutes 分")
            Row {
                TextButton(enabled = !failed && name !in protected, onClick = { editing = name to label }) { Text("分数を変更") }
                TextButton(enabled = !failed, onClick = { onSave(name, null) }) { Text("外す") }
            }
        }
    }
    Button(enabled = !failed, onClick = { picking = true }) { Text("アプリを追加") }
    if (picking) AlertDialog(onDismissRequest = { picking = false }, title = { Text("アプリを選ぶ") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            apps.distinctBy { it.packageName }.filter { it.packageName !in protected }.forEach { app ->
                TextButton(onClick = { picking = false; editing = app.packageName to app.label }) { Text(app.label) }
            }
        }
    }, confirmButton = { TextButton(onClick = { picking = false }) { Text("閉じる") } })
    editing?.let { (name, label) ->
        if (!failed) AppLimitChoices(label, limits[name], { onSave(name, it) }, { editing = null })
    }
}
