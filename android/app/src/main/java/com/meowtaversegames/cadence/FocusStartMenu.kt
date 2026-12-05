package com.meowtaversegames.cadence

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

@Composable
fun FocusStartMenu(signedIn: Boolean, enabled: Boolean, start: (String, Int) -> Unit, dismiss: () -> Unit) {
    HomeDialogTheme {
        AlertDialog(onDismissRequest = dismiss, title = { Text("手動の集中") }, text = {
            Column {
                if (!signedIn) Text("サインインすると、ほかの端末と集中を共有できます")
                Text("一時停止と終えるは、PC かほかの道具から行えます")
                listOf("focus" to 25, "focus" to 50, "break" to 5, "break" to 10).forEach { (phase, minutes) ->
                    TextButton(enabled = enabled, onClick = { start(phase, minutes) }) {
                        Text("${if (phase == "focus") "集中" else "休憩"} $minutes 分を始める")
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text("閉じる") } })
    }
}
