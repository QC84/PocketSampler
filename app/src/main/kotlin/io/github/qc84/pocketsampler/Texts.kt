package io.github.qc84.pocketsampler

import android.content.Context

/** The words that the screen and the notification share. */
fun statusTitle(state: CatchState): Int = when (state.phase) {
    Phase.OFF -> R.string.off
    Phase.STOPPED -> R.string.stopped
    Phase.STOPPING -> R.string.stopping
    Phase.FAILED -> R.string.failed
    Phase.CATCHING -> if (state.verdict == Verdict.SILENT) R.string.silent else R.string.catching
}

fun saveText(context: Context, save: Save): String? = when (save) {
    Save.None -> null
    Save.Saving -> context.getString(R.string.saving)
    is Save.Done -> context.getString(
        when (save.trouble) {
            null -> R.string.saved
            Save.Trouble.REFUSED -> R.string.rename_failed
            Save.Trouble.GONE -> R.string.rename_gone
        },
        "$RAW/${save.name}.flac",
    )
    is Save.Failed -> context.getString(
        when (save.reason) {
            Save.Reason.NOTHING_YET -> R.string.nothing_yet
            Save.Reason.NO_SPACE -> R.string.no_space
            Save.Reason.OTHER -> R.string.save_failed
        },
    )
}
