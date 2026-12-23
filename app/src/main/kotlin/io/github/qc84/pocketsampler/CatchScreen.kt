package io.github.qc84.pocketsampler

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Debug
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

val Orange = Color(0xFFFF9F43) // the selected marker's colour in scarve
val Green = Color(0xFF4CAF7A)
val Yellow = Color(0xFFE8C547)
val Red = Color(0xFFE5534B)
private val Colors = darkColorScheme(
    primary = Orange,
    onPrimary = Color(0xFF1B1206),
    secondaryContainer = Color(0xFF5A3A14),
    onSecondaryContainer = Color(0xFFFFE3C2),
    background = Color(0xFF14161A),
    surface = Color(0xFF14161A),
    surfaceVariant = Color(0xFF2A2E35),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors) {
    Surface(Modifier.fillMaxSize(), content = content)
}

@Composable
fun CatchScreen(
    state: CatchState,
    meters: StateFlow<Meters>,
    minutes: Int,
    choices: List<Int>,
    refused: Boolean,
    onMinutes: (Int) -> Unit,
    onStart: () -> Unit,
    onSave: () -> Unit,
    onAskStop: () -> Unit,
    onKeep: () -> Unit,
    onStop: () -> Unit,
    onSettings: () -> Unit,
    onRename: (Uri, String) -> Unit,
    onCaptures: () -> Unit,
) {
    if (state.askingStop) {
        AlertDialog(
            onDismissRequest = onKeep,
            title = { Text(stringResource(R.string.ask_stop)) },
            text = { Text(stringResource(R.string.ask_stop_help)) },
            confirmButton = { TextButton(onStop) { Text(stringResource(R.string.stop)) } },
            dismissButton = { TextButton(onKeep) { Text(stringResource(R.string.cancel)) } },
        )
    }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.app_name), Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge, color = Orange,
            )
            OutlinedButton(onCaptures) { Text(stringResource(R.string.cut)) }
        }
        Status(state)
        if (state.phase == Phase.CATCHING || state.phase == Phase.STOPPED) {
            Running(state, meters, onSave, onAskStop)
        } else if (state.phase != Phase.STOPPING) {
            Ready(minutes, choices, refused, onMinutes, onStart, onSettings)
        }
        saveText(LocalContext.current, state.save)?.let {
            val failed = state.save is Save.Failed || (state.save as? Save.Done)?.trouble != null
            Text(it, color = if (failed) Red else Green)
        }
        (state.save as? Save.Done)?.let { Rename(it, onRename) }
    }
}

@Composable
private fun Status(state: CatchState) {
    val problem = state.phase == Phase.STOPPED || state.phase == Phase.FAILED ||
        state.verdict == Verdict.SILENT
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(statusTitle(state)),
            style = MaterialTheme.typography.headlineMedium,
            color = if (problem) Red else MaterialTheme.colorScheme.onSurface,
        )
        val help = when {
            state.phase == Phase.OFF -> R.string.off_help
            state.phase == Phase.STOPPED -> R.string.stopped_help
            state.phase == Phase.STOPPING -> R.string.stopping_help
            state.phase == Phase.FAILED -> R.string.failed_help
            else -> when (state.verdict) {
                Verdict.SILENT -> R.string.silent_help
                Verdict.QUIET -> R.string.quiet
                Verdict.CLIPPING -> R.string.clipping
                Verdict.OK -> R.string.level_ok
            }
        }
        Text(stringResource(help), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Ready(
    minutes: Int,
    choices: List<Int>,
    refused: Boolean,
    onMinutes: (Int) -> Unit,
    onStart: () -> Unit,
    onSettings: () -> Unit,
) {
    Text(stringResource(R.string.how_much), style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in choices) {
            FilterChip(
                selected = choice == minutes,
                onClick = { onMinutes(choice) },
                label = { Text(stringResource(R.string.minutes, choice)) },
            )
        }
    }
    val chosen = minutes in choices
    Text(
        if (chosen) {
            val share = percent(bufferBytes(minutes), phoneMemory(LocalContext.current))
            stringResource(R.string.memory, bufferMegabytes(minutes), share)
        } else {
            stringResource(R.string.choose)
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onStart, Modifier.fillMaxWidth().height(56.dp), enabled = chosen) {
        Text(stringResource(R.string.start))
    }
    if (refused) {
        Text(stringResource(R.string.refused), color = Red)
        OutlinedButton(onSettings) { Text(stringResource(R.string.settings)) }
    } else {
        Text(
            stringResource(R.string.consent_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Running(
    state: CatchState, meters: StateFlow<Meters>, onSave: () -> Unit, onAskStop: () -> Unit,
) {
    MetersNow(meters)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(
            progress = { state.heldSeconds.toFloat() / maxOf(1, state.totalSeconds) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.held, clock(state.heldSeconds), clock(state.totalSeconds)),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MemoryUsed()
    }
    Button(onSave, Modifier.fillMaxWidth().height(72.dp)) {
        Text(stringResource(R.string.save), style = MaterialTheme.typography.titleLarge)
    }
    OutlinedButton(onAskStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.stop)) }
    Text(
        stringResource(R.string.running_help, RAW),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What the whole app really uses, not only the sound. */
@Composable
private fun MemoryUsed() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val used by produceState(0L, lifecycle) {
        // Not in the background: catching may last for hours.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = withContext(Dispatchers.Default) { Debug.getPss() * 1024 } // takes a moment
                delay(2000)
            }
        }
    }
    if (used > 0) {
        Text(
            stringResource(R.string.memory_used, used / MB, percent(used, phoneMemory(context))),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** In bytes. */
private fun phoneMemory(context: Context): Long {
    val info = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return info.totalMem
}

@Composable
private fun Rename(saved: Save.Done, onRename: (Uri, String) -> Unit) {
    // Kept when the phone is turned.
    var name by rememberSaveable(saved.file, saved.name) { mutableStateOf(saved.name) }
    // Once the file has its name, only a button is left.
    var open by rememberSaveable(saved.file, saved.renames) {
        mutableStateOf(saved.renames == 0 || saved.trouble != null)
    }
    if (!open) {
        OutlinedButton({ open = true }) { Text(stringResource(R.string.rename)) }
        return
    }
    val focus = LocalFocusManager.current
    val wanted = safeName(name)
    val rename = {
        focus.clearFocus() // closes the keyboard
        when (wanted) {
            "" -> {}
            saved.name -> open = false // that name is fine
            else -> onRename(saved.file, name)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.new_name)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { rename() }),
        )
        OutlinedButton(rename, enabled = wanted.isNotEmpty()) { Text(stringResource(R.string.ok)) }
    }
}

/** Like `scatch monitor`: two bars, their peak markers, and a scale in dB under them. */
@Composable
private fun MetersNow(meters: StateFlow<Meters>) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val state by meters.collectAsStateWithLifecycle()
    Meter(stringResource(R.string.left), state.left, state.leftMarker)
    Meter(stringResource(R.string.right), state.right, state.rightMarker)
    Row {
        Spacer(Modifier.width(LABEL))
        Scale(Modifier.weight(1f))
    }
    // Always there, so that nothing moves when it lights up.
    Text(
        stringResource(R.string.clip),
        Modifier
            .align(Alignment.End)
            .background(if (state.clip) Red else MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelMedium,
        color = if (state.clip) Color.White else MaterialTheme.colorScheme.outline,
    )
}

private val LABEL = 24.dp
private const val YELLOW_DB = -12f
private const val RED_DB = -3f
private const val SCALE_STEP_DB = 12

/** Where a level is on the bar: 0 is the left end, 1 the right one. */
private fun place(db: Float) = 1 - db / FLOOR_DB

/** Green, then yellow from -12 dB, then red from -3 dB. */
@Composable
private fun Meter(label: String, db: Float, marker: Float) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.width(LABEL))
    val empty = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        drawRect(empty)
        val yellow = place(YELLOW_DB)
        val red = place(RED_DB)
        for ((from, to, color) in listOf(
            Triple(0f, yellow, Green), Triple(yellow, red, Yellow), Triple(red, 1f, Red),
        )) {
            val end = minOf(place(db), to)
            if (end > from) {
                drawRect(color, Offset(from * size.width, 0f), Size((end - from) * size.width, size.height))
            }
        }
        if (marker > FLOOR_DB) {
            val width = 2.dp.toPx()
            drawRect(Color.White, Offset(place(marker) * (size.width - width), 0f), Size(width, size.height))
        }
    }
}

/** A tick and its number every 12 dB, from -60 to 0. */
@Composable
private fun Scale(modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.labelSmall.copy(color = color)
    Canvas(modifier.height(24.dp)) {
        for (db in FLOOR_DB.toInt()..0 step SCALE_STEP_DB) {
            val x = place(db.toFloat()) * size.width
            drawLine(color, Offset(x, 0f), Offset(x, 4.dp.toPx()), 1.dp.toPx())
            val text = measurer.measure(db.toString(), style)
            // Under its tick, but never outside.
            val left = (x - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
            drawText(text, topLeft = Offset(left, 6.dp.toPx()))
        }
    }
}

/** 75 -> "1:15". */
fun clock(seconds: Int): String = "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
