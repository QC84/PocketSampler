package io.github.qc84.pocketsampler

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Which screen is shown. */
sealed interface Stage {
    data object Catching : Stage
    data object Choosing : Stage // the list of captures
    data class Opening(val name: String) : Stage
    data class CantOpen(val name: String, val why: Why) : Stage
    data class Cutting(val recording: Recording) : Stage

    enum class Why { NOT_SOUND, TOO_LONG, NO_SPACE, OTHER }
}

/**
 * Everything behind the cutting screen. Android keeps it when the phone is turned.
 *
 * All of it is used from the main thread. The slow work, opening and saving, is done
 * in order by [worker]: so a recording is never closed while it is being saved.
 */
class Carving(private val app: Application) : AndroidViewModel(app) {
    var stage by mutableStateOf<Stage>(Stage.Catching)
        private set
    var captures by mutableStateOf<List<Capture>?>(null) // null: not looked for yet
        private set

    /** Which list is shown: [RAW] or [SLICED]. */
    var folder by mutableStateOf(RAW)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var marks by mutableStateOf(Marks(1))
        private set
    var view by mutableStateOf(View(1))
    var loop by mutableStateOf(false)
        private set
    private var placed by mutableStateOf<Int?>(null)

    /** On while its button is held, or after a tap on it. */
    var shift by mutableStateOf(false)
    var player by mutableStateOf<Player?>(null)
        private set
    var cantPlay by mutableStateOf(false)
        private set
    var save by mutableStateOf<Save>(Save.None)
        private set

    private var silence: NearSilence? = null
    private var shown = false // the app is on the screen

    private val known = KnownTags(app)
    private val ticks = app.getSharedPreferences("ticks", Context.MODE_PRIVATE)

    /** The recordings that were ticked, by their number in Android's list: it stays when they are renamed. */
    var ticked by mutableStateOf(ticks.all.keys.toSet())
        private set
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)

    // Another app wants to be heard, a call for example.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(Player.ATTRIBUTES)
        .setOnAudioFocusChangeListener { if (it < 0) stopPlaying() }
        .build()

    // While catching we don't ask for the focus, so the one above says nothing: a phone that
    // rings, or a call, is noticed here.
    private val calls = AudioManager.OnModeChangedListener { if (it != AudioManager.MODE_NORMAL) stopPlaying() }

    // The headphones were unplugged: don't go on through the speaker.
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = stopPlaying()
    }

    init {
        app.registerReceiver(
            unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED,
        )
        audio.addOnModeChangedListener(app.mainExecutor, calls)
    }

    fun choose() {
        close()
        stage = Stage.Choosing
        refresh()
    }

    /** Files may come and go while we are in the background. */
    fun refresh() {
        if (stage != Stage.Choosing) return
        val wanted = folder
        thread(name = "captures") {
            val found = try {
                captures(app.contentResolver, wanted)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Can't list the captures", e)
                emptyList()
            }
            main.post { if (folder == wanted) captures = found }
        }
    }

    fun show(wanted: String) {
        if (folder == wanted) return
        folder = wanted
        captures = null
        refresh()
    }

    fun ticked(capture: Capture) = capture.file.lastPathSegment in ticked

    /** "I took what I wanted from this one." */
    fun tick(capture: Capture, on: Boolean) {
        val key = capture.file.lastPathSegment ?: return
        ticks.edit { if (on) putBoolean(key, true) else remove(key) }
        ticked = if (on) ticked + key else ticked - key
    }

    fun back() {
        if (stage == Stage.Choosing) stage = Stage.Catching else choose()
    }

    /** [name] is not known for a file that comes from Android's file picker. */
    fun open(file: Uri, name: String? = null) {
        close()
        val opening = Stage.Opening(name.orEmpty())
        stage = opening
        progress = 0f
        // Pressing Back, or opening another file, replaces the stage: this one is then given up.
        fun wanted() = stage === opening
        worker.execute {
            var title = opening.name
            val result = try {
                title = name ?: safeName(nameOf(app.contentResolver, file).orEmpty()).ifEmpty { "sample" }
                val begun = System.nanoTime()
                val input = app.contentResolver.openInputStream(file) ?: throw IOException("can't open $file")
                val recording = input.use {
                    Recording.open(it, title, app.cacheDir) { done ->
                        progress = done
                        wanted()
                    }
                }
                Log.i(TAG, "Opened in ${(System.nanoTime() - begun) / 1_000_000} ms")
                recording?.let(Stage::Cutting)
            } catch (e: Exception) {
                Log.e(TAG, "Can't open $file", e)
                Stage.CantOpen(
                    title,
                    when {
                        e is NotFlac || e is EOFException -> Stage.Why.NOT_SOUND
                        e is TooLong -> Stage.Why.TOO_LONG
                        diskFull(e) -> Stage.Why.NO_SPACE
                        else -> Stage.Why.OTHER
                    },
                )
            }
            main.post {
                if (result == null) return@post
                if (!wanted()) {
                    (result as? Stage.Cutting)?.recording?.close()
                    return@post
                }
                if (result is Stage.Cutting) {
                    marks = Marks(result.recording.size)
                    view = View(result.recording.size)
                    placed = null
                }
                stage = result
                keepAwake()
            }
        }
    }

    private fun close() {
        stopPlaying()
        letSleep()
        cantPlay = false
        save = Save.None
        val recording = (stage as? Stage.Cutting)?.recording ?: return
        worker.execute { recording.close() } // after a save that is still being written
    }

    // ---- the markers -------------------------------------------------------

    /** While playing too: the change is heard almost at once. */
    fun mark(new: Marks) {
        marks = new
        player?.move(new.start, new.end)
    }

    /** Both markers go back to the ends, unlocked, and everything is shown. */
    fun reset() {
        mark(Marks(marks.length))
        view = View(marks.length)
    }

    fun goTo(marker: Marker) {
        marks = marks.select(marker) // selecting doesn't move it
        view = view.show(marks)
    }

    // ---- listening ---------------------------------------------------------

    /** [on] is false when another app is on the screen, or a call. */
    fun shown(on: Boolean) {
        shown = on
        if (on) {
            keepAwake()
        } else {
            stopPlaying()
            letSleep()
        }
    }

    /** Only on the cutting screen: it takes a little battery. */
    private fun keepAwake() {
        val recording = (stage as? Stage.Cutting)?.recording ?: return
        if (!shown || silence != null) return
        silence = try {
            NearSilence(recording.rate)
        } catch (e: RuntimeException) { // playing may still work, and says so if it doesn't
            Log.w(TAG, "Can't keep the sound output awake", e)
            null
        }
    }

    private fun letSleep() {
        silence?.stop()
        silence = null
    }

    fun loop(on: Boolean) {
        loop = on
        player?.loop = on
    }

    /** Where Shift + Play starts. It stays there while playing, to listen to the same place again. */
    fun putCursor(frame: Int) {
        placed = frame
    }

    /** Null when it isn't between the markers: then it isn't shown, and not used. */
    val cursor: Int? get() = placed?.takeIf { it in marks.start until marks.end }

    /** From Start, or from the cursor with Shift. */
    fun play() {
        val recording = (stage as? Stage.Cutting)?.recording ?: return
        stopPlaying()
        cantPlay = false
        val origin = cursor.takeIf { shift } ?: marks.start
        // Other apps make a pause, except while catching: that would leave a hole in the buffer.
        if (Catch.state.value.phase != Phase.CATCHING) audio.requestAudioFocus(focus)
        player = try {
            Player(recording, marks.start, marks.end, origin, loop)
        } catch (e: RuntimeException) { // no sound output, or a rate that Android refuses
            Log.e(TAG, "Can't play", e)
            cantPlay = true
            audio.abandonAudioFocusRequest(focus)
            null
        }
    }

    fun stopPlaying() {
        val playing = player ?: return
        player = null
        if (playing.failed) cantPlay = true
        playing.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    // ---- saving ------------------------------------------------------------

    fun suggestedName(recording: Recording) = sampleName(recording.name, marks.start / recording.rate)

    /** Used before, and how many times. */
    fun knownTags() = known.all()

    fun save(typed: String, chosen: List<String>) {
        val recording = (stage as? Stage.Cutting)?.recording ?: return
        val name = safeName(typed).ifEmpty { safeName(suggestedName(recording)) }
        val slice = recording.slice(marks.start, marks.end)
        val from = preciseClock(marks.start, recording.rate)
        val to = preciseClock(marks.end, recording.rate)
        val tags = mutableMapOf(
            "TITLE" to typed.trim().ifEmpty { name },
            "COMMENT" to "From ${recording.name}.flac, $from to $to", // like scarve
        )
        if (chosen.isNotEmpty()) tags["GENRE"] = joinTags(chosen)
        save = Save.Saving
        worker.execute {
            var result = save(app.contentResolver, slice, recording.rate, SLICED, name, tags)
            if (result is Save.Done) {
                known.add(chosen)
                result = result.copy(tags = tagsOf(app.contentResolver, result.file))
            }
            // Another recording may be open by now.
            main.post { if ((stage as? Stage.Cutting)?.recording === recording) save = result }
        }
    }

    /** The app is closed for good. A save that has begun still goes to its end. */
    override fun onCleared() {
        close()
        stage = Stage.Catching // an opening is given up
        app.unregisterReceiver(unplugged)
        audio.removeOnModeChangedListener(calls)
        worker.shutdown()
    }
}

/** "1:12.500" */
fun preciseClock(frame: Int, rate: Int): String {
    val ms = Math.round(1000.0 * frame / rate)
    return "%d:%02d.%03d".format(java.util.Locale.ROOT, ms / 60_000, ms / 1000 % 60, ms % 1000)
}
