package io.github.qc84.pocketsampler

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import kotlinx.coroutines.flow.update

private const val TAG = "PocketSampler"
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
    private var shown: List<Any>? = null // what the notification says now

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_SAVE -> save()
            ACTION_STOP -> stopSelf()
        }
        // A tap on an old notification may start us with nothing to do.
        if (ring == null) stopSelf()
        return START_NOT_STICKY // the sound would be gone anyway
    }

    override fun onDestroy() {
        stopCatching()
        worker?.join()
        projection?.stop()
        saver.shutdown() // a save that has begun still finishes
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
                show {
                    it.copy(
                        heldSeconds = ring.size / RATE,
                        left = levels.meters[0],
                        right = levels.meters[1],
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
            show { it.copy(phase = Phase.STOPPED, left = FLOOR_DB, right = FLOOR_DB) }
        }
    }

    private fun stopCatching() {
        catching = false
    }

    private fun save() {
        val sound = ring?.snapshot() ?: return
        if (sound.size == 0) {
            show { it.copy(save = Save.Failed(Save.Reason.NOTHING_YET)) }
            return
        }
        val name = defaultName(LocalDateTime.now())
        show { it.copy(save = Save.Saving) }
        saver.execute {
            val result = try {
                Save.Done(saveCatch(contentResolver, sound, RATE, name))
            } catch (e: Exception) {
                Log.e(TAG, "Can't save", e)
                Save.Failed(if (diskFull(e)) Save.Reason.NO_SPACE else Save.Reason.OTHER)
            }
            show { it.copy(save = result) }
        }
    }

    private fun diskFull(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

    /** Tell the screen, and the notification if it has something new to say. */
    private fun show(change: (CatchState) -> CatchState) {
        Catch.changes.update(change)
        synchronized(this) {
            val state = Catch.state.value
            val says = listOf(state.phase, state.verdict == Verdict.SILENT, state.save)
            if (says == shown || state.phase == Phase.OFF) return
            shown = says
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
        }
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
        val text = saveText(this, state.save) ?: when {
            state.phase == Phase.STOPPED -> getString(R.string.stopped_help)
            state.verdict == Verdict.SILENT -> getString(R.string.silent_help)
            else -> getString(R.string.keeps_last, state.totalSeconds / 60)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(statusTitle(state)))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC) // Save works on the lock screen too
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(button(R.string.save, ACTION_SAVE))
            .addAction(button(R.string.stop, ACTION_STOP))
            .build()
    }

    private fun button(label: Int, action: String): Notification.Action {
        val intent = PendingIntent.getService(this, 0, intent(this, action), PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(this, R.drawable.ic_notification)
        return Notification.Action.Builder(icon, getString(label), intent).build()
    }

    companion object {
        const val ACTION_SAVE = "save"
        const val ACTION_STOP = "stop"
        private const val ACTION_START = "start"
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
