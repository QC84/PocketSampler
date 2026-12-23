package io.github.qc84.pocketsampler

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the service tells the screen and the notification. */
data class CatchState(
    val phase: Phase = Phase.OFF,
    val heldSeconds: Int = 0,
    val totalSeconds: Int = 0,
    val left: Float = FLOOR_DB,
    val right: Float = FLOOR_DB,
    val verdict: Verdict = Verdict.OK,
    val save: Save = Save.None,
)

/** STOPPED: nothing new comes in, but the sound held can still be saved. */
enum class Phase { OFF, CATCHING, STOPPED, FAILED }

sealed interface Save {
    data object None : Save
    data object Saving : Save
    data class Done(val name: String) : Save
    data class Failed(val reason: Reason) : Save

    enum class Reason { NOTHING_YET, NO_SPACE, OTHER }
}

/** The service and the screen are in the same process, so sharing this is enough. */
object Catch {
    val changes = MutableStateFlow(CatchState())
    val state: StateFlow<CatchState> = changes
}
