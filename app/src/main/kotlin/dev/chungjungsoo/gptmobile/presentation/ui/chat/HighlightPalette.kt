package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun HighlightPalette(color: Int, label: String, onSelect: (Int, String) -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("highlight_palette", 0)
    var open by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var hex by remember { mutableStateOf("FFD600") }
    var custom by remember { mutableStateOf(prefs.all.filterValues { it is Int }.mapValues { it.value as Int }) }
    val colors = mapOf(
        "Yellow" to 0xFFFFD600.toInt(),
        "Green" to 0xFF66BB6A.toInt(),
        "Pink" to 0xFFF48FB1.toInt(),
        "Blue" to 0xFF64B5F6.toInt()
    ) + custom
    Row {
        androidx.compose.foundation.layout.Box {
            TextButton(onClick = { open = true }) {
                androidx.compose.foundation.layout.Box(Modifier.size(18.dp).background(Color(color), CircleShape))
                Text("  $label ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                colors.forEach { (title, value) ->
                    DropdownMenuItem(text = { Text(title) }, leadingIcon = {
                        androidx.compose.foundation.layout.Box(Modifier.size(20.dp).background(Color(value), CircleShape))
                    }, onClick = {
                        onSelect(value, title)
                        open = false
                    })
                }
                DropdownMenuItem(text = { Text("Create colour") }, onClick = {
                    open = false
                    creating = true
                })
            }
        }
    }
    if (creating) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("New highlight colour") },
            text = {
                androidx.compose.foundation.layout.Column {
                    OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") })
                    OutlinedTextField(hex, { hex = it.removePrefix("#").take(6) }, label = { Text("Hex colour") })
                }
            },
            confirmButton = {
                val value = hex.toIntOrNull(16)?.takeIf { hex.length == 6 }?.or(0xFF000000.toInt())
                TextButton(enabled = name.isNotBlank() && value != null, onClick = {
                    if (value != null) {
                        val title = name.trim()
                        prefs.edit().putInt(title, value).apply()
                        custom = custom + (title to value)
                        onSelect(value, title)
                        creating = false
                        name = ""
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } }
        )
    }
}
