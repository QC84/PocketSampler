package io.github.qc84.pocketsampler

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private val Orange = Color(0xFFFF9F43) // the selected marker's colour in scarve
private val Green = Color(0xFF4CAF7A)
private val Yellow = Color(0xFFE8C547)
private val Red = Color(0xFFE5534B)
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
fun CatchScreen(
    state: CatchState,
    minutes: Int,
    choices: List<Int>,
    refused: Boolean,
    onMinutes: (Int) -> Unit,
    onStart: () -> Unit,
    onSave: () -> Unit,
    onStop: () -> Unit,
    onSettings: () -> Unit,
) = MaterialTheme(colorScheme = Colors) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, color = Orange)
            Status(state)
            if (state.phase == Phase.CATCHING || state.phase == Phase.STOPPED) {
                Running(state, onSave, onStop)
            } else {
                Ready(minutes, choices, refused, onMinutes, onStart, onSettings)
            }
            saveText(LocalContext.current, state.save)?.let {
                Text(it, color = if (state.save is Save.Failed) Red else Green)
            }
        }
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
        if (chosen) stringResource(R.string.memory, bufferMegabytes(minutes))
        else stringResource(R.string.choose),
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
private fun Running(state: CatchState, onSave: () -> Unit, onStop: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meter(stringResource(R.string.left), state.left)
        Meter(stringResource(R.string.right), state.right)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(
            progress = { state.heldSeconds.toFloat() / maxOf(1, state.totalSeconds) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.held, clock(state.heldSeconds), clock(state.totalSeconds)),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Button(onSave, Modifier.fillMaxWidth().height(72.dp)) {
        Text(stringResource(R.string.save), style = MaterialTheme.typography.titleLarge)
    }
    OutlinedButton(onStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.stop)) }
    Text(
        stringResource(R.string.running_help, state.totalSeconds / 60, FOLDER),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Green, then yellow from -12 dB, then red from -3 dB, like `scatch monitor`. */
@Composable
private fun Meter(label: String, db: Float) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.width(24.dp))
    val empty = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        drawRect(empty)
        val level = 1 - db / FLOOR_DB
        for ((from, to, color) in listOf(
            Triple(0f, 0.8f, Green), Triple(0.8f, 0.95f, Yellow), Triple(0.95f, 1f, Red),
        )) {
            val end = minOf(level, to)
            if (end > from) {
                drawRect(color, Offset(from * size.width, 0f), Size((end - from) * size.width, size.height))
            }
        }
    }
}

/** 75 -> "1:15". */
fun clock(seconds: Int): String = "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
