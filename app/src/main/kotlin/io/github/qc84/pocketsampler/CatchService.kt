package io.github.qc84.pocketsampler

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import java.time.LocalDateTime
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val RATE = 48_000
private const val CHUNK = RATE / 20 // read 20 times per second: also how often the meters move
private const val CHANNEL_ID = "catch"
private const val NOTIFICATION_ID = 1

/**
 * Keeps catching while you are in another app.
 *
 * Android calls this a foreground service: it must show a notification for as
 * long as it runs. That is where the Save button is.
 */
class CatchService : Service() {
    private var projection: MediaProjection? = null
    private var ring: Ring? = null

    @Volatile private var catching = false
    private var worker: Thread? = null

    // One at a time: a second save waits for the first. Its sound is frozen at once.
    private val saver = Executors.newSingleThreadExecutor()
    private val scope = MainScope()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_SAVE -> save()
            ACTION_RENAME -> rename(intent)
            ACTION_ASK_STOP -> askStop(true)
            ACTION_KEEP -> askStop(false)
            ACTION_STOP -> stop()
        }
        // A tap on an old notification may start us with nothing to do.
        if (ring == null) stopSelf()
        return START_NOT_STICKY // the sound would be gone anyway
    }

    /** Stop empties the buffer, so it is asked first. A notification can only ask with its own buttons. */
    private fun askStop(asking: Boolean) {
        Catch.changes.update {
            val running = it.phase == Phase.CATCHING || it.phase == Phase.STOPPED
            it.copy(askingStop = asking && running)
        }
    }

    /** A save that has begun goes to its end first: without us, Android may freeze the app. */
    private fun stop() {
        Catch.changes.update { if (it.phase == Phase.OFF) it else it.copy(phase = Phase.STOPPING, askingStop = false) }
        stopCatching()
        saver.execute { stopSelf() }
    }

    override fun onDestroy() {
        scope.cancel()
        stopCatching()
        worker?.join()
        projection?.stop()
        // Android removes the notification when the service stops, but one of our last
        // updates may arrive just after that and stay there for good.
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        saver.shutdown()
        // A failure stays on the screen; anything else is over.
        Catch.changes.update { if (it.phase == Phase.FAILED) it else CatchState(save = it.save) }
        super.onDestroy()
    }

    private fun start(intent: Intent) {
        if (ring != null) return
        val seconds = intent.getIntExtra(EXTRA_SECONDS, 0)
        val consent = intent.getParcelableExtra(EXTRA_CONSENT, Intent::class.java)
        Catch.changes.value = CatchState(Phase.CATCHING, totalSeconds = seconds)
        try {
            createChannel()
            // Android wants the notification first, then the permission is used.
            startForeground(
                NOTIFICATION_ID, notification(Catch.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            val manager = getSystemService(MediaProjectionManager::class.java)
            val granted = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, consent!!))
            projection = granted
            granted.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() = stopCatching() // taken back by the user, or by Android
            }, Handler(Looper.getMainLooper()))
            val recorder = recorder(granted)
            val sound = Ring(seconds * RATE, RATE)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "recording didn't start" }
            ring = sound
            catching = true
            scope.launch { keepNotificationUpToDate() }
            worker = thread(name = "catch") { listen(recorder, sound) }
        } catch (e: Exception) {
            Log.e(TAG, "Can't start catching", e)
            Catch.changes.value = CatchState(Phase.FAILED)
        }
    }

    @SuppressLint("MissingPermission") // asked by MainActivity; if it was taken back, start() says it failed
    private fun recorder(projection: MediaProjection): AudioRecord {
        val sources = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        return AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(sources)
            .setAudioFormat(format)
            .setBufferSizeInBytes(RATE * CHANNELS * Float.SIZE_BYTES) // 1 s, in case the phone is busy
            .build()
    }

    /** The capture thread: from Android to the ring, until told to stop. */
    private fun listen(recorder: AudioRecord, ring: Ring) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val levels = Levels(RATE)
        val sound = FloatArray(CHUNK * CHANNELS)
        try {
            while (catching) {
                val count = recorder.read(sound, 0, sound.size, AudioRecord.READ_BLOCKING)
                if (count < 0) {
                    Log.e(TAG, "Android stopped the recording: error $count")
                    break
                }
                val frames = count / CHANNELS
                ring.write(sound, frames)
                levels.add(sound, frames)
                Catch.changes.update {
                    it.copy(
                        heldSeconds = ring.size / RATE,
                        left = levels.meters[0],
                        right = levels.meters[1],
                        leftMarker = levels.markers[0],
                        rightMarker = levels.markers[1],
                        clip = levels.clip,
                        verdict = levels.verdict,
                    )
                }
            }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "No memory left for more sound", e)
        } finally {
            catching = false
            recorder.release()
            // Keep the service, and the sound it holds: it can still be saved.
            Catch.changes.update {
                it.copy(
                    phase = if (it.phase == Phase.STOPPING) Phase.STOPPING else Phase.STOPPED,
                    left = FLOOR_DB, right = FLOOR_DB,
                    leftMarker = FLOOR_DB, rightMarker = FLOOR_DB, clip = false,
                )
            }
        }
    }

    private fun stopCatching() {
        catching = false
    }

    private fun save() {
        val sound = ring?.snapshot() ?: return
        if (sound.size == 0) {
            Catch.changes.update { it.copy(save = Save.Failed(Save.Reason.NOTHING_YET)) }
            return
        }
        val name = defaultName(LocalDateTime.now())
        Catch.changes.update { it.copy(save = Save.Saving) }
        saver.execute {
            val result = try {
                saveCatch(contentResolver, sound, RATE, name)
            } catch (e: Exception) {
                Log.e(TAG, "Can't save", e)
                Save.Failed(if (diskFull(e)) Save.Reason.NO_SPACE else Save.Reason.OTHER)
            }
            Catch.changes.update { it.copy(save = result) }
        }
    }

    private fun diskFull(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

    /** The name was typed in the notification itself. */
    private fun rename(intent: Intent) {
        val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(EXTRA_NAME) ?: return
        Catch.rename(this, intent.data ?: return, typed.toString())
    }

    /** The state changes 20 times per second, but the notification only when its words do. */
    private suspend fun keepNotificationUpToDate() {
        val manager = getSystemService(NotificationManager::class.java)
        Catch.state
            .distinctUntilChangedBy { listOf(it.phase, it.verdict == Verdict.SILENT, it.save, it.askingStop) }
            .filter { it.phase != Phase.OFF }
            .collect { manager.notify(NOTIFICATION_ID, notification(it)) }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.channel), NotificationManager.IMPORTANCE_DEFAULT,
        )
        channel.setSound(null, null) // or we would catch our own "ding"
        channel.enableVibration(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(state: CatchState): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (state.askingStop) getString(R.string.ask_stop_help) else saveText(this, state.save) ?: when {
            state.phase == Phase.STOPPED -> getString(R.string.stopped_help)
            state.phase == Phase.STOPPING -> getString(R.string.stopping_help)
            state.verdict == Verdict.SILENT -> getString(R.string.silent_help)
            else -> getString(R.string.keeps_last, state.totalSeconds / 60)
        }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (state.askingStop) R.string.ask_stop else statusTitle(state)))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC) // Save works on the lock screen too
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (state.askingStop) {
            return builder.addAction(button(R.string.stop, ACTION_STOP))
                .addAction(button(R.string.cancel, ACTION_KEEP)).build()
        }
        builder.addAction(button(R.string.save, ACTION_SAVE))
        (state.save as? Save.Done)?.let { builder.addAction(renameButton(it.file)) }
        return builder.addAction(button(R.string.stop, ACTION_ASK_STOP)).build()
    }

    private fun button(label: Int, action: String): Notification.Action {
        val intent = PendingIntent.getService(this, 0, intent(this, action), PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(this, R.drawable.ic_notification)
        return Notification.Action.Builder(icon, getString(label), intent).build()
    }

    /** Opens a text field in the notification. Its text comes back in the intent. */
    private fun renameButton(file: Uri): Notification.Action {
        val intent = PendingIntent.getService(
            this, 0, intent(this, ACTION_RENAME).setData(file),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, // Android adds the text to it
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_notification)
        return Notification.Action.Builder(icon, getString(R.string.rename), intent)
            .addRemoteInput(RemoteInput.Builder(EXTRA_NAME).setLabel(getString(R.string.new_name)).build())
            .build()
    }

    companion object {
        const val ACTION_SAVE = "save"
        const val ACTION_ASK_STOP = "ask-stop"
        const val ACTION_KEEP = "keep"
        const val ACTION_STOP = "stop"
        private const val ACTION_START = "start"
        private const val ACTION_RENAME = "rename"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_SECONDS = "seconds"
        private const val EXTRA_CONSENT = "consent"

        fun intent(context: Context, action: String): Intent =
            Intent(context, CatchService::class.java).setAction(action)

        fun start(context: Context, seconds: Int, consent: Intent) {
            context.startForegroundService(
                intent(context, ACTION_START)
                    .putExtra(EXTRA_SECONDS, seconds)
                    .putExtra(EXTRA_CONSENT, consent),
            )
        }
    }
}
