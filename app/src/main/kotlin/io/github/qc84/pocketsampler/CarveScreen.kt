package io.github.qc84.pocketsampler

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldLabelPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlinx.coroutines.delay

// How the buttons feel. First guesses, to be tuned by trying them.
private const val CROSSING_SECONDS = 8.0 // holding an arrow crosses the screen in this time
private const val RAMP_SECONDS = 1.0 // time to reach full speed
private const val TAP_SHARE = 1 / 1000.0 // how much of the screen one tap moves
private const val TAP_ZOOM = 2.0
private const val ZOOM_RATE = 2.0 // held: how many times it doubles in one second
private const val SLIDE_SECONDS = 0.7 // how long the view takes to slide to the marker
private const val SHIFT_MOVE = 5.0 // how many times faster the arrows go with Shift
private const val SHIFT_ZOOM = 3.0 // the same for the zoom: a tap then zooms 8 times instead of 2
private const val HOLD_MS = 250L // pressed for longer than this, a button is held
private const val FINGER_TAP_MS = 500L // a finger that stays longer on the waves isn't a tap
private val TAPS_APART = 48.dp // how far from the first tap the second one of a double tap can be
private val ZOOM_SLIDE = 100.dp // after a double tap, a finger that slides this far zooms 2 times
private val LOCK_SLIDE = 32.dp // how far a finger slides on the Start or End button to lock that marker
private val REACH = 28.dp // how near a finger must be to take a marker

private val Lane = Color(0xFF191D22)
private val LaneOutside = Color(0xFF0F1215)
private val Wave = Color(0xFF6FB7E8)
private val WaveOutside = Color(0xFF38464F)
private val LoopOn = Color(0xFF2F6B4F)
private val ShiftOn = Color(0xFFFFE3C2)
private val TagBox = Color(0xFF2B4257)
private val Unselected = Color(0xFFA9B2BC)

// ---- the list ---------------------------------------------------------------

/** [folder] is the list that is shown, [RAW] or [SLICED]. Only the raw recordings can be ticked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChooseScreen(
    captures: List<Capture>?, folder: String, ticked: (Capture) -> Boolean,
    onFolder: (String) -> Unit, onTick: (Capture, Boolean) -> Unit,
    onOpen: (Capture) -> Unit, onPick: () -> Unit, onBack: () -> Unit,
) {
    val folders = listOf(RAW to R.string.raw, SLICED to R.string.sliced)
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = PaddingValues(24.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(stringResource(R.string.captures), onBack)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    folders.forEachIndexed { i, (path, label) ->
                        SegmentedButton(
                            selected = path == folder,
                            onClick = { onFolder(path) },
                            shape = SegmentedButtonDefaults.itemShape(i, folders.size),
                            icon = {},
                        ) { Text(stringResource(label)) }
                    }
                }
                Text(
                    stringResource(R.string.internal, folder),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onPick) { Text(stringResource(R.string.open_file)) }
                Text(
                    stringResource(R.string.open_file_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (captures?.isEmpty() == true) {
                    Text(stringResource(if (folder == RAW) R.string.no_captures else R.string.no_samples))
                }
            }
        }
        items(captures.orEmpty(), key = { it.file }) { capture ->
            val done = folder == RAW && ticked(capture)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f).clickable { onOpen(capture) }.padding(vertical = 14.dp)
                        .alpha(if (done) 0.5f else 1f),
                ) {
                    Text(capture.name, style = MaterialTheme.typography.titleMedium)
                    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    Text(
                        "${clock(capture.seconds)} · ${date.format(Date(capture.saved))}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TagBoxes(capture.tags, Modifier.padding(top = 6.dp))
                }
                if (folder == RAW) {
                    val description = stringResource(R.string.ticked, capture.name)
                    Checkbox(done, { onTick(capture, it) }, Modifier.semantics { contentDescription = description })
                }
            }
            HorizontalDivider()
        }
    }
}

/** The tags of a file, only to look at. */
@Composable
private fun TagBoxes(tags: List<String>, modifier: Modifier = Modifier) {
    if (tags.isEmpty()) return
    FlowRow(
        modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (tag in tags) {
            Surface(shape = MaterialTheme.shapes.large, color = TagBox, contentColor = Color.White) {
                Text(tag, Modifier.padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Header(
    title: String, onBack: () -> Unit, button: @Composable () -> Unit = {},
) = Row(verticalAlignment = Alignment.CenterVertically) {
    val back = stringResource(R.string.back)
    TextButton(onBack, Modifier.semantics { contentDescription = back }) {
        Text("←", style = MaterialTheme.typography.titleLarge)
    }
    Text(
        title, Modifier.weight(1f),
        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    button()
}

/** While a recording is being read, or when it can't be. */
@Composable
fun OpeningScreen(stage: Stage, progress: Float, onBack: () -> Unit) = Column(
    Modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
) {
    if (stage is Stage.CantOpen) {
        Header(stage.name, onBack)
        val why = when (stage.why) {
            Stage.Why.NOT_SOUND -> R.string.not_sound
            Stage.Why.TOO_LONG -> R.string.too_long
            Stage.Why.NO_SPACE -> R.string.no_space_to_open
            Stage.Why.OTHER -> R.string.cant_open
        }
        Text(stringResource(why), color = Red)
    } else {
        Header((stage as? Stage.Opening)?.name.orEmpty(), onBack)
        Text(stringResource(R.string.opening))
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    }
}

// ---- cutting ----------------------------------------------------------------

@Composable
fun CarveScreen(carving: Carving, recording: Recording, onBack: () -> Unit) {
    val playing = carving.player != null
    var cursor by remember { mutableIntStateOf(-1) } // -1: not playing
    LaunchedEffect(carving.player) {
        val player = carving.player
        while (player != null && !player.finished) {
            withFrameNanos { cursor = player.position(it) }
        }
        cursor = -1
        if (player != null) carving.stopPlaying()
    }
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming) {
        NameSample(
            suggested = carving.suggestedName(recording),
            known = remember { carving.knownTags() },
            onSave = { name, tags ->
                naming = false
                carving.save(name, tags)
            },
            onCancel = { naming = false },
        )
    }

    var resetting by rememberSaveable { mutableStateOf(false) }
    if (resetting) {
        AskReset(
            onReset = {
                resetting = false
                carving.reset()
            },
            onCancel = { resetting = false },
        )
    }

    // A sleeping screen would stop the sound, like leaving the app does.
    val awake = if (playing) Modifier.keepScreenOn() else Modifier
    BoxWithConstraints(awake.fillMaxSize().safeDrawingPadding()) {
        // What is left once everything else is on the screen. Turned, the phone is too low: it scrolls.
        val written = (carving.save as? Save.Done)?.tags.orEmpty()
        val others = if (written.isEmpty()) 500.dp else 550.dp
        val waves = (maxHeight - others).coerceIn(160.dp, 440.dp)
        Column(
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween, // the Save button goes to the very bottom
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(recording.name, onBack) {
                    IconButton({ resetting = true }) {
                        Icon(
                            painterResource(R.drawable.ic_reset), stringResource(R.string.reset),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (recording.cutShort) Text(stringResource(R.string.cut_short), color = Yellow)
                Overview(carving, recording) { cursor }
                Waves(carving, recording, { cursor }, Modifier.fillMaxWidth().height(waves))
                MarkersAndLoop(carving, recording.rate)
                Nudges(carving)
                Listen(carving, playing)
                sampleText(carving)?.let { (text, color) -> Text(text, color = color) }
                if (written.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.written), style = MaterialTheme.typography.bodyMedium)
                        TagBoxes(written)
                    }
                }
            }
            Button(
                {
                    carving.stopPlaying()
                    naming = true
                },
                Modifier.padding(top = 12.dp).fillMaxWidth().height(56.dp),
                enabled = carving.save != Save.Saving,
                colors = ButtonDefaults.filledTonalButtonColors(),
            ) { Text(stringResource(R.string.save_sample), style = MaterialTheme.typography.titleMedium) }
        }
    }
}

@Composable
private fun AskReset(onReset: () -> Unit, onCancel: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    title = { Text(stringResource(R.string.ask_reset)) },
    text = { Text(stringResource(R.string.ask_reset_help)) },
    confirmButton = { TextButton(onReset) { Text(stringResource(R.string.reset_short)) } },
    dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
)

@Composable
private fun MarkersAndLoop(carving: Carving, rate: Int) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val marks = carving.marks
    val colors = MaterialTheme.colorScheme
    Toggle(
        stringResource(R.string.marker_start, preciseClock(marks.start, rate)), marks.selected == Marker.START,
        colors.secondaryContainer, colors.onSecondaryContainer, Modifier.weight(1.5f).onSlide { carving.turnLock(Marker.START) }, Marker.START in marks.locked,
    ) { carving.goTo(Marker.START) }
    // Another colour: orange means "this marker is selected".
    Toggle(stringResource(R.string.loop), carving.loop, LoopOn, Color.White, Modifier.weight(1f)) {
        carving.loop(!carving.loop)
    }
    Toggle(
        stringResource(R.string.marker_end, preciseClock(marks.end, rate)), marks.selected == Marker.END,
        colors.secondaryContainer, colors.onSecondaryContainer, Modifier.weight(1.5f).onSlide { carving.turnLock(Marker.END) }, Marker.END in marks.locked,
    ) { carving.goTo(Marker.END) }
}

private fun Carving.turnLock(marker: Marker) = mark(marks.select(marker).turnLock(marker))

/** A finger that slides far enough on a button, in any direction: the phone vibrates, and it isn't a tap any more. */
@Composable
private fun Modifier.onSlide(action: () -> Unit): Modifier {
    val buzz = LocalHapticFeedback.current
    val slide by rememberUpdatedState(action)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false) // the button uses it too
            var moved = false
            var done = false
            while (true) {
                val finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                val way = (finger.position - down.position).getDistance()
                if (way >= viewConfiguration.touchSlop) moved = true
                if (moved) finger.consume() // or the button would be pressed, or the page would scroll
                if (!finger.pressed) break
                if (!done && way > LOCK_SLIDE.toPx()) {
                    done = true
                    slide()
                    buzz.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }
        }
    }
}

/** Material's own chips are too wide: the times, or six lengths, need the room. */
@Composable
fun Toggle(
    label: String, on: Boolean, color: Color, textColor: Color, modifier: Modifier,
    locked: Boolean = false, onClick: () -> Unit,
) = Surface(
    selected = on,
    onClick = onClick,
    modifier = modifier.height(44.dp),
    shape = MaterialTheme.shapes.small,
    color = if (on) color else Color.Transparent,
    contentColor = if (on) textColor else MaterialTheme.colorScheme.onSurface,
    border = if (on) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (locked) {
            Icon(painterResource(R.drawable.ic_lock), stringResource(R.string.locked), Modifier.size(14.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun sampleText(carving: Carving): Pair<String, Color>? = if (carving.cantPlay) {
    stringResource(R.string.cant_play) to Red
} else when (val save = carving.save) {
    Save.None -> null
    Save.Saving -> stringResource(R.string.saving) to Green
    is Save.Done -> stringResource(R.string.saved, "$SLICED/${save.name}.flac") to Green
    is Save.Failed -> stringResource(
        if (save.reason == Save.Reason.NO_SPACE) R.string.no_space_for_sample else R.string.sample_failed,
    ) to Red
}

@Composable
private fun Listen(carving: Carving, playing: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Shift(carving, Modifier.weight(1f).height(72.dp))
    Button(
        { if (playing) carving.stopPlaying() else carving.play() },
        // As wide as the three buttons above it, with their gaps.
        Modifier.weight(3f).padding(start = 4.dp).height(72.dp),
    ) {
        val label = when {
            playing -> R.string.stop_playing
            carving.shift && carving.cursor != null -> R.string.play_from_cursor
            else -> R.string.play
        }
        Text(stringResource(label), style = MaterialTheme.typography.titleLarge, maxLines = 1)
    }
}

/** Hold it while pressing something else, or tap it to keep it on until the next tap. */
@Composable
private fun Shift(carving: Carving, modifier: Modifier) {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    var locked by rememberSaveable { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (pressed) {
            held = false
            delay(HOLD_MS)
            held = true
        }
    }
    val on = locked || pressed
    LaunchedEffect(on) { carving.shift = on }
    Button(
        onClick = { if (held) held = false else locked = !locked },
        modifier,
        contentPadding = PaddingValues(0.dp),
        colors = if (on) {
            ButtonDefaults.buttonColors(ShiftOn, Color.Black)
        } else {
            ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
        },
        border = if (on) null else ButtonDefaults.outlinedButtonBorder(true),
        interactionSource = touches,
    ) { Text(stringResource(R.string.shift), style = MaterialTheme.typography.titleMedium) }
}

/** Move the selected marker, and zoom around it: a tap for one step, or hold. */
@Composable
private fun Nudges(carving: Carving) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val times = if (carving.shift) 2 else 1 // with Shift, the buttons show that they go faster
    val free = carving.marks.selected !in carving.marks.locked

    @Composable
    fun move(sign: Int, label: String, description: Int) = HoldButton(
        label.repeat(times), stringResource(description), free, Modifier.weight(1f).height(64.dp),
        onTap = {
            val step = maxOf(1, (carving.view.span * TAP_SHARE * carving.moveSpeed).toInt())
            carving.mark(carving.marks.moveTo(carving.marks.position + sign * step))
            carving.view = carving.view.show(carving.marks)
        },
        onHold = {
            var place = carving.marks.position.toDouble()
            val slack = carving.view.misplaced(carving.marks)
            val move = { seconds: Double, held: Double ->
                val speed = carving.view.span / CROSSING_SECONDS * carving.moveSpeed * minOf(1.0, held / RAMP_SECONDS)
                place = (place + sign * speed * seconds).coerceIn(0.0, carving.marks.length.toDouble())
                carving.mark(carving.marks.moveTo(place.toInt()))
                carving.view = carving.view.follow(carving.marks, slack * maxOf(0.0, 1 - held / SLIDE_SECONDS))
            }
            move
        },
    )

    @Composable
    fun zoom(sign: Int, label: String, description: Int) = HoldButton(
        label.repeat(times), stringResource(description), true, Modifier.weight(1f).height(64.dp),
        onTap = { carving.zoomToMarker(Math.pow(TAP_ZOOM, sign * carving.zoomSpeed)) },
        onHold = { { seconds, _ -> carving.zoomToMarker(Math.pow(2.0, sign * ZOOM_RATE * carving.zoomSpeed * seconds)) } },
    )
    move(-1, "◀", R.string.earlier)
    zoom(-1, "−", R.string.zoom_out)
    zoom(1, "+", R.string.zoom_in)
    move(1, "▶", R.string.later)
}

private val Carving.moveSpeed get() = if (shift) SHIFT_MOVE else 1.0
private val Carving.zoomSpeed get() = if (shift) SHIFT_ZOOM else 1.0

private fun Carving.zoomToMarker(factor: Double) {
    view = view.show(marks).zoom(factor, marks.position.toDouble())
}

/**
 * [onTap] is called once. Held, [onHold] is called at the start, and what it returns
 * is called for every picture, with the seconds since the last one and since the start.
 */
@Composable
private fun HoldButton(
    label: String, description: String, enabled: Boolean, modifier: Modifier,
    onTap: () -> Unit, onHold: () -> (Double, Double) -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    var held by remember { mutableStateOf(false) }
    val hold by rememberUpdatedState(onHold)
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        held = false
        delay(HOLD_MS)
        held = true
        val move = hold()
        val begun = withFrameNanos { it }
        var last = begun
        while (true) withFrameNanos {
            move((it - last) / 1e9, (it - begun) / 1e9)
            last = it
        }
    }
    OutlinedButton(
        onClick = { if (held) held = false else onTap() }, // also called at the end of a hold
        modifier.semantics { contentDescription = description },
        enabled = enabled,
        contentPadding = PaddingValues(0.dp),
        interactionSource = touches,
    ) { Text(label, style = MaterialTheme.typography.headlineSmall, maxLines = 1) }
}

/** The peaks to draw, measured again only when the view changes. */
private class Columns(private val recording: Recording) {
    private var view: View? = null
    private var low = FloatArray(0)
    private var high = FloatArray(0)
    private var lines = FloatArray(0)
    private val paint = android.graphics.Paint()

    /** One vertical line per pixel, left above right. Between [from] and [to] it is brighter. */
    fun draw(scope: DrawScope, new: View, from: Float, to: Float, gap: Float) = with(scope) {
        val count = size.width.toInt()
        if (count < 1) return@with
        if (new != view || low.size != count * CHANNELS) {
            if (low.size != count * CHANNELS) {
                low = FloatArray(count * CHANNELS)
                high = FloatArray(count * CHANNELS)
                lines = FloatArray(count * 4)
            }
            recording.columns(new, count, low, high)
            view = new
        }
        val lane = (size.height - gap) / CHANNELS
        val first = from.toInt().coerceIn(0, count)
        val last = to.toInt().coerceIn(first, count)
        for (channel in 0 until CHANNELS) {
            val top = channel * (lane + gap)
            val middle = top + lane / 2
            drawRect(LaneOutside, Offset(0f, top), Size(size.width, lane))
            drawRect(Lane, Offset(first.toFloat(), top), Size((last - first).toFloat(), lane))
            for (column in 0 until count) {
                val x = column + 0.5f
                val at = column * CHANNELS + channel
                lines[column * 4] = x
                lines[column * 4 + 1] = middle - high[at] * lane / 2 - 0.5f // never thinner than a pixel
                lines[column * 4 + 2] = x
                lines[column * 4 + 3] = middle - low[at] * lane / 2 + 0.5f
            }
            drawIntoCanvas {
                paint.strokeWidth = 1f
                paint.color = WaveOutside.toArgb()
                it.nativeCanvas.drawLines(lines, 0, first * 4, paint)
                it.nativeCanvas.drawLines(lines, last * 4, (count - last) * 4, paint)
                paint.color = Wave.toArgb()
                it.nativeCanvas.drawLines(lines, first * 4, (last - first) * 4, paint)
            }
        }
    }
}

/** Kept as a picture, or the waves would be drawn again each time the cursor above them moves. */
private fun Modifier.still() = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)

/** The whole recording, with a frame around the part that is shown below. A finger moves that part. */
@Composable
private fun Overview(carving: Carving, recording: Recording, cursor: () -> Int) {
    val columns = remember(recording) { Columns(recording) }
    val whole = remember(recording) { View(recording.size) }
    Box(Modifier.fillMaxWidth().height(48.dp)) {
        Canvas(Modifier.fillMaxSize().still()) {
            val marks = carving.marks
            columns.draw(
                this, whole, (whole.share(marks.start.toDouble()) * size.width).toFloat(),
                (whole.share(marks.end.toDouble()) * size.width).toFloat(), 1.dp.toPx(),
            )
        }
        Canvas(
            Modifier.fillMaxSize().graphicsLayer().systemGestureExclusion().pointerInput(recording) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var x = down.position.x
                    while (true) {
                        val view = carving.view
                        carving.view = view.scroll(whole.at((x / size.width).toDouble()) - view.at(0.5))
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        x = change.position.x
                    }
                }
            },
        ) {
            val view = carving.view
            val left = (whole.share(view.left) * size.width).toFloat()
            val width = maxOf(2.dp.toPx(), (view.span / whole.span * size.width).toFloat())
            drawRect(
                Color.White, Offset(left, 0f), Size(width, size.height),
                style = Stroke(1.5.dp.toPx()),
            )
            if (cursor() >= 0) line(Color.White, (whole.share(cursor().toDouble()) * size.width).toFloat())
        }
    }
}

private fun DrawScope.line(color: Color, x: Float) =
    drawLine(color, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())

/** What the fingers on the waves are doing, once they have moved enough to know. */
private enum class Touch { DRAG, SCROLL, ZOOM }

/**
 * The visible part. One finger moves a marker or scrolls, two fingers zoom. Like in Google Maps, a
 * double tap zooms in, and zooms both ways if its second tap slides down or up; a tap with two
 * fingers zooms out. With Shift, a tap puts the play cursor.
 */
@Composable
private fun Waves(carving: Carving, recording: Recording, cursor: () -> Int, modifier: Modifier) {
    val columns = remember(recording) { Columns(recording) }
    val padlock = painterResource(R.drawable.ic_lock)
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().still()) {
            val view = carving.view
            val marks = carving.marks
            columns.draw(
                this, view, (view.share(marks.start.toDouble()) * size.width).toFloat(),
                (view.share(marks.end.toDouble()) * size.width).toFloat(), 6.dp.toPx(),
            )
        }
        Canvas(
            Modifier.fillMaxSize().graphicsLayer().systemGestureExclusion().pointerInput(recording) {
                val reach = REACH.toPx()
                var tapped: Long? = null // when the last tap ended, and where
                var tappedAt = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun frame(x: Float) = carving.view.at((x / size.width).toDouble())
                    val touched = frame(down.position.x)
                    val marker = carving.marks.near(touched, reach / size.width * carving.view.span)
                    val begun = mutableMapOf(down.id to down.position) // where each finger was put
                    var doing: Touch? = null // a finger always trembles a little: that is still a tap
                    var drag: Drag? = null
                    val second = tapped?.let { down.uptimeMillis - it < viewConfiguration.doubleTapTimeoutMillis } == true &&
                        (down.position - tappedAt).getDistance() < TAPS_APART.toPx()
                    tapped = null
                    var last = down.uptimeMillis
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                        last = event.changes.maxOf { it.uptimeMillis }
                        val fingers = event.changes.filter { it.pressed }
                        if (fingers.isEmpty()) break
                        for (finger in fingers) begun.putIfAbsent(finger.id, finger.position)
                        if (doing == null) {
                            val way = fingers.map { it.position - begun.getValue(it.id) }
                                .firstOrNull { it.getDistance() >= viewConfiguration.touchSlop } ?: continue
                            doing = when {
                                begun.size > 1 -> Touch.SCROLL
                                second && abs(way.y) > abs(way.x) -> Touch.ZOOM
                                marker == null -> Touch.SCROLL
                                marker in carving.marks.locked -> Touch.SCROLL
                                else -> Touch.DRAG
                            }
                            if (doing == Touch.DRAG && marker != null) {
                                carving.mark(carving.marks.select(marker))
                                drag = Drag(carving.marks, carving.view)
                            }
                        }
                        if (fingers.size > 1) doing = Touch.SCROLL // a second finger came: the marker is left there
                        if (doing == Touch.DRAG && drag != null) {
                            drag.move((event.calculatePan().x / size.width).toDouble())
                            carving.mark(drag.marks)
                            carving.view = drag.view
                        } else if (doing == Touch.ZOOM) {
                            val factor = Math.pow(2.0, (event.calculatePan().y / ZOOM_SLIDE.toPx()).toDouble())
                            carving.view = carving.view.zoom(factor, touched)
                        } else {
                            val centre = event.calculateCentroid(useCurrent = false)
                            if (centre == Offset.Unspecified) continue
                            carving.view = carving.view
                                .zoom(event.calculateZoom().toDouble(), frame(centre.x))
                                .let { it.scroll(-event.calculatePan().x / size.width * it.span) }
                        }
                    }
                    if (doing != null || last - down.uptimeMillis > FINGER_TAP_MS) return@awaitEachGesture
                    val middle = frame(begun.values.map { it.x }.average().toFloat())
                    when {
                        begun.size > 2 -> Unit
                        begun.size == 2 -> carving.view = carving.view.zoom(1 / TAP_ZOOM, middle)
                        carving.shift -> carving.putCursor(touched.toInt())
                        second -> carving.view = carving.view.zoom(TAP_ZOOM, touched)
                        else -> {
                            if (marker != null) carving.mark(carving.marks.select(marker))
                            tapped = last
                            tappedAt = down.position
                        }
                    }
                }
            },
        ) {
            val view = carving.view
            val marks = carving.marks
            for (marker in listOf(Marker.END, Marker.START)) {
                val frame = if (marker == Marker.START) marks.start else marks.end
                val x = (view.share(frame.toDouble()) * size.width).toFloat()
                if (x < -1f || x > size.width + 1f) continue
                val color = if (marks.selected == marker) Orange else Unselected
                line(color, x)
                // A flag at the top for Start, at the bottom for End, on the side of the sound that is kept.
                val locked = marker in marks.locked
                val flag = if (locked) Size(22.dp.toPx(), 20.dp.toPx()) else Size(18.dp.toPx(), 12.dp.toPx())
                val corner = if (marker == Marker.START) Offset(x, 0f) else Offset(x - flag.width, size.height - flag.height)
                drawRect(color, corner, flag)
                if (locked) {
                    val side = 16.dp.toPx()
                    translate(corner.x + (flag.width - side) / 2, corner.y + (flag.height - side) / 2) {
                        with(padlock) { draw(Size(side, side), colorFilter = ColorFilter.tint(Color.Black)) }
                    }
                }
            }
            carving.cursor?.let { place ->
                val x = (view.share(place.toDouble()) * size.width).toFloat()
                line(Color.White.copy(alpha = if (cursor() >= 0) 0.4f else 1f), x) // dimmer than the moving one
                val half = 7.dp.toPx()
                drawPath(
                    Path().apply {
                        moveTo(x - half, 0f)
                        lineTo(x + half, 0f)
                        lineTo(x, half * 1.4f)
                        close()
                    },
                    Color.White,
                )
            }
            if (cursor() >= 0) line(Color.White, (view.share(cursor().toDouble()) * size.width).toFloat())
        }
    }
}

@Composable
private fun NameSample(
    suggested: String, known: Map<String, Int>, onSave: (String, List<String>) -> Unit, onCancel: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(suggested) }
    var tags by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val typing = rememberTextFieldState() // the tag that isn't finished yet
    val save = { onSave(name, (tags + typedTags(typing.text.toString())).distinct()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.save_sample)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.new_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                TagField(
                    tags, typing,
                    onAdd = { tags = (tags + it).distinct() },
                    onRemove = { tags = tags - it },
                    onDone = save,
                )
                val suggestions = suggestTags(known, typing.text.toString(), tags)
                if (suggestions.isNotEmpty()) {
                    Text(stringResource(R.string.used_before), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (tag in suggestions) SuggestionChip(
                            onClick = {
                                tags = tags + tag
                                typing.clearText()
                            },
                            label = { Text(tag) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(save) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A text field where each finished tag sits in its own small box. A tap on it removes it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagField(
    tags: List<String>, typing: TextFieldState,
    onAdd: (List<String>) -> Unit, onRemove: (String) -> Unit, onDone: () -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val box = OutlinedTextFieldDefaults.decorator(
        typing,
        enabled = true,
        lineLimits = TextFieldLineLimits.SingleLine,
        outputTransformation = null,
        interactionSource = touches,
        labelPosition = TextFieldLabelPosition.Cutout(isAlwaysMinimized = true), // the tags need the room
        label = { Text(stringResource(R.string.tags)) },
    )
    BasicTextField(
        typing,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp), // the label is on the border
        inputTransformation = {
            // A space ends the tag. Several may come at once, when they are pasted.
            val text = asCharSequence().toString()
            val end = text.indexOfLast(Char::isWhitespace) + 1
            if (end > 0) onAdd(typedTags(text.take(end)))
            val rest = withoutSeparators(text.drop(end))
            if (rest != text) replace(0, length, rest)
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        onKeyboardAction = { onDone() },
        interactionSource = touches,
        decorator = { text ->
            box.Decoration {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    for (tag in tags) {
                        val remove = stringResource(R.string.remove_tag, tag)
                        Surface(
                            onClick = { onRemove(tag) },
                            modifier = Modifier.semantics { contentDescription = remove },
                            shape = MaterialTheme.shapes.large, color = TagBox, contentColor = Color.White,
                        ) { Text("$tag ✕", Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) }
                    }
                    Box(Modifier.widthIn(min = 60.dp)) { text() }
                }
            }
        },
    )
}
