package app.atomic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// Atomic — import trace screen: the on-screen log of every import
// step, for screenshotting after a failed import. Settings →
// Developer → Import trace. Polls the store (same pattern as the
// benchmark live readout) so new lines appear while the screen is
// open, and keeps the newest line visible — the failure is at the
// end. Copy puts the whole trace on the clipboard; Clear empties
// it (in memory and on disk).
// SPDX-License-Identifier: GPL-3.0-or-later

@Composable
fun TraceScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    var lines by remember { mutableStateOf(ImportTrace.lines()) }
    var notice by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        while (true) {
            delay(300)
            lines = ImportTrace.lines()
        }
    }
    // Keep the newest line visible: the failure is at the end.
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal)
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) {
                Text("Back", color = AtomicColors.onBackground)
            }
            Text(
                "Import trace",
                color = AtomicColors.onBackground,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            "Every step of Add game / Add folder, timestamped. After a failed " +
                "import, screenshot this screen — the last line is where it died.",
            color = AtomicColors.muted,
            fontSize = 14.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(ImportTrace.text()))
                    notice = "Trace copied (${lines.size} lines)"
                },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
            ) {
                Text("Copy trace", color = androidx.compose.ui.graphics.Color.White)
            }
            Button(
                onClick = {
                    ImportTrace.clear()
                    lines = emptyList()
                    notice = "Trace cleared"
                },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
            ) {
                Text("Clear", color = androidx.compose.ui.graphics.Color.White)
            }
        }
        notice?.let { text ->
            Spacer(Modifier.height(8.dp))
            Text(text, color = AtomicColors.muted, fontSize = 14.sp)
        }
        Spacer(Modifier.height(12.dp))
        if (lines.isEmpty()) {
            Text(
                "No trace lines yet — tap Add game or Add folder first.",
                color = AtomicColors.muted,
                fontSize = 14.sp,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
            ) {
                items(lines) { line ->
                    Text(
                        line,
                        color = AtomicColors.onBackground,
                        fontSize = 13.sp,
                        style = AtomicMono,
                    )
                }
            }
        }
    }
}
