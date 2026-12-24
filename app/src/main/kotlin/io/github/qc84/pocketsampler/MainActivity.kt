package io.github.qc84.pocketsampler

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val SECONDS = "seconds"
private val FLAC_TYPES = arrayOf("audio/flac", "audio/x-flac") // apps don't agree on its name

/**
 * Shows the screens: [CatchScreen], and those for cutting, whose state is in [Carving].
 *
 * For catching, it asks for what Android requires, in this order: the permissions (once), then
 * the consent to record (at every start), then hands it to [CatchService].
 */
class MainActivity : ComponentActivity() {
    private var seconds by mutableIntStateOf(0) // 0: not chosen yet, there is no guessed default
    private var refused by mutableStateOf(false)

    private val carving by viewModels<Carving>()

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) carving.open(file)
    }

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refused = !allowed(Manifest.permission.RECORD_AUDIO)
            // Without notifications there is no Save button there, but the one here works.
            if (!refused) askConsent.launch(consentIntent())
        }

    private val askConsent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val consent = result.data
            if (result.resultCode == RESULT_OK && consent != null) {
                CatchService.start(this, seconds, consent)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, whatever the phone's theme.
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        seconds = getPreferences(MODE_PRIVATE).getInt(SECONDS, 0)
        setContent {
            val state by Catch.state.collectAsStateWithLifecycle()
            AppTheme {
                BackHandler(carving.stage != Stage.Catching, carving::back)
                when (val stage = carving.stage) {
                    Stage.Catching -> CatchScreen(
                        state = state,
                        meters = Catch.meters,
                        seconds = seconds,
                        refused = refused,
                        onSeconds = {
                            seconds = it
                            getPreferences(MODE_PRIVATE).edit { putInt(SECONDS, it) }
                        },
                        onStart = ::start,
                        onSave = { startService(CatchService.intent(this, CatchService.ACTION_SAVE)) },
                        onAskStop = { startService(CatchService.intent(this, CatchService.ACTION_ASK_STOP)) },
                        onKeep = { startService(CatchService.intent(this, CatchService.ACTION_KEEP)) },
                        onStop = { startService(CatchService.intent(this, CatchService.ACTION_STOP)) },
                        onSettings = ::openSettings,
                        onRename = { file, name -> Catch.rename(this, file, name) },
                        onCaptures = carving::choose,
                    )
                    Stage.Choosing -> ChooseScreen(
                        captures = carving.captures,
                        folder = carving.folder,
                        ticked = carving::ticked,
                        onFolder = carving::show,
                        onTick = carving::tick,
                        onOpen = { carving.open(it.file, it.name) },
                        onPick = { pickFile.launch(FLAC_TYPES) },
                        onBack = carving::back,
                    )
                    is Stage.Opening, is Stage.CantOpen -> OpeningScreen(stage, carving.progress, carving::back)
                    is Stage.Cutting -> CarveScreen(carving, stage.recording, carving::back)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (allowed(Manifest.permission.RECORD_AUDIO)) refused = false
        carving.refresh()
    }

    override fun onStart() {
        super.onStart()
        carving.shown(true)
    }

    /** Another app is on the screen, or a call. Turning the phone doesn't count. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) carving.shown(false)
    }

    private fun start() {
        val wanted = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        if (wanted.all(::allowed)) askConsent.launch(consentIntent()) else askPermissions.launch(wanted)
    }

    private fun allowed(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun consentIntent(): Intent {
        val manager = getSystemService(MediaProjectionManager::class.java)
        // From Android 14, one app can be chosen instead of the whole phone. We need it all.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
    }

    private fun openSettings() = startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
    )
}
