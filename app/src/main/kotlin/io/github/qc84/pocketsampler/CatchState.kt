package io.github.qc84.pocketsampler

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What the service tells the screen and the notification. */
data class CatchState(
    val phase: Phase = Phase.OFF,
    val heldSeconds: Int = 0,
    val totalSeconds: Int = 0,
    val verdict: Verdict = Verdict.OK,
    val save: Save = Save.None,
    val askingStop: Boolean = false, // "Stop?" is on the screen and in the notification
)

/** What moves all the time, 20 times per second. Apart, so that only the meters are drawn again. */
data class Meters(
    val left: Float = FLOOR_DB,
    val right: Float = FLOOR_DB,
    val leftMarker: Float = FLOOR_DB,
    val rightMarker: Float = FLOOR_DB,
    val clip: Boolean = false,
)

/**
 * STOPPED: Android ended the recording. The sound held can still be saved.
 * STOPPING: Stop was pressed, and a save is still being written.
 */
enum class Phase { OFF, CATCHING, STOPPED, STOPPING, FAILED }

sealed interface Save {
    data object None : Save
    data object Saving : Save

    /** [file] is how Android finds it again. [renames] changes at each try, even a failed one. */
    data class Done(
        val file: Uri,
        val name: String,
        val renames: Int = 0,
        val trouble: Trouble? = null,
        val tags: List<String> = emptyList(), // read back from the file
    ) : Save

    /** Why a file couldn't be renamed. */
    enum class Trouble { REFUSED, GONE }

    data class Failed(val reason: Reason) : Save

    enum class Reason { NOTHING_YET, NO_SPACE, OTHER }
}

/** The service and the screen are in the same process, so sharing this is enough. */
object Catch {
    val changes = MutableStateFlow(CatchState())
    val state: StateFlow<CatchState> = changes
    val meters = MutableStateFlow(Meters())

    /** Works without the service too: a file can be renamed after Stop. */
    fun rename(context: Context, file: Uri, wanted: String) {
        val resolver = context.applicationContext.contentResolver
        thread(name = "rename") {
            var name: String? = null
            var trouble: Save.Trouble? = null
            try {
                name = renameFile(resolver, file, wanted)
            } catch (e: Exception) {
                Log.e(TAG, "Can't rename $file", e)
                trouble = if (e is FileGone) Save.Trouble.GONE else Save.Trouble.REFUSED
            }
            changes.update {
                val save = it.save
                // Another sound may have been saved meanwhile: then that one is on the screen.
                if (save !is Save.Done || save.file != file) return@update it
                it.copy(
                    save = save.copy(
                        name = name ?: save.name,
                        renames = save.renames + 1,
                        trouble = trouble,
                    ),
                )
            }
        }
    }
}
