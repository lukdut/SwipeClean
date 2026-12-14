package com.lukdut.swipeclean

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lukdut.swipeclean.ui.AppViewModel
import com.lukdut.swipeclean.ui.SwipeScreen
import com.lukdut.swipeclean.ui.SettingsScreen
import com.lukdut.swipeclean.ui.TrashScreen
import com.lukdut.swipeclean.ui.theme.SwipeCleanTheme

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()
    private var analysisShortcut by mutableIntStateOf(0)
    private var photoAccess by mutableStateOf(PhotoAccess.DENIED)

    override fun onResume() {
        super.onResume()
        // A selection can change in Settings without the permission flags changing.
        refreshPhotoAccess()
    }

    private fun refreshPhotoAccess() {
        photoAccess = resolvePhotoAccess(Build.VERSION.SDK_INT) {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        when (photoAccess) {
            PhotoAccess.DENIED -> viewModel.onAccessDenied()
            else -> viewModel.setAppVisible(true, partialAccess = photoAccess == PhotoAccess.SELECTED)
        }
    }

    override fun onStop() {
        viewModel.setAppVisible(false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleAnalysisShortcut(intent)
        enableEdgeToEdge()

        setContent {
            SwipeCleanTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var showTrash by rememberSaveable { mutableStateOf(false) }
                    var showSettings by rememberSaveable { mutableStateOf(false) }
                    var openSettingsAtAnalysis by rememberSaveable { mutableStateOf(false) }
                    val permissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions()
                    ) {
                        // Synchronous results need not trigger another onResume.
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) refreshPhotoAccess()
                    }
                    val requestPhotos: () -> Unit = {
                        permissionLauncher.launch(photoPermissions(Build.VERSION.SDK_INT))
                    }

                    var pendingModelUpdate by rememberSaveable { mutableStateOf(false) }
                    val notificationPermissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission()
                    ) {
                        // Android permits foreground work even if notification permission is denied.
                        viewModel.startAnalysis(updateModel = pendingModelUpdate)
                    }

                    val startAnalysis: (Boolean) -> Unit = { updateModel ->
                        pendingModelUpdate = updateModel
                        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                                this@MainActivity, Manifest.permission.POST_NOTIFICATIONS
                            ) != PackageManager.PERMISSION_GRANTED) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else viewModel.startAnalysis(updateModel)
                    }

                    LaunchedEffect(analysisShortcut) {
                        if (analysisShortcut > 0) {
                            showTrash = false
                            showSettings = true
                            openSettingsAtAnalysis = true
                        }
                    }

                    // Handle the system trash or permanent deletion request (API 30+).
                    val deleteLauncher = rememberLauncherForActivityResult(
                        StartIntentSenderForResult()
                    ) { result ->
                        if (result.resultCode == Activity.RESULT_OK) {
                            viewModel.onDeleteCompleted()
                        } else if (result.data?.hasExtra(StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true) {
                            onDeleteLaunchFailed()
                        } else {
                            viewModel.clearDeleteRequest()
                        }
                    }

                    val pendingDeleteSender by viewModel.pendingDeleteSender.collectAsState()
                    val settings by viewModel.settings.collectAsState()
                    val analysis by viewModel.analysisProgress.collectAsState()
                    val modelState by viewModel.modelState.collectAsState()
                    val hasAnalysisResults by viewModel.hasAnalysisResults.collectAsState()
                    val progressReset by viewModel.progressReset.collectAsState()
                    val feedbackReset by viewModel.feedbackReset.collectAsState()
                    val feedbackCount by viewModel.feedbackCount.collectAsState()
                    val isLoading by viewModel.isLoading.collectAsState()
                    BackHandler(enabled = photoAccess != PhotoAccess.DENIED && (showTrash || showSettings)) {
                        showTrash = false
                        showSettings = false
                        openSettingsAtAnalysis = false
                    }
                    LaunchedEffect(pendingDeleteSender) {
                        val sender = pendingDeleteSender ?: return@LaunchedEffect
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            if (photoAccess != PhotoAccess.DENIED && viewModel.claimDeleteRequest(sender)) {
                                try {
                                    deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                                } catch (_: RuntimeException) {
                                    onDeleteLaunchFailed()
                                }
                            }
                        }
                    }

                    when {
                        photoAccess == PhotoAccess.DENIED -> PhotoPermissionScreen(
                            onRequest = requestPhotos,
                            onOpenSettings = {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null)))
                            }
                        )
                        showSettings -> SettingsScreen(
                            settings = settings,
                            analysis = analysis,
                            hasAnalysisResults = hasAnalysisResults,
                            openAtAnalysis = openSettingsAtAnalysis,
                            progressReset = progressReset,
                            feedbackCount = feedbackCount,
                            feedbackReset = feedbackReset,
                            onPersonalization = viewModel::setPersonalization,
                            onDeletionMode = viewModel::setDeletionMode,
                            onForgetFeedback = viewModel::forgetFeedback,
                            isLoading = isLoading,
                            onSortOrder = viewModel::setSortOrder,
                            onPriority = viewModel::setPriority,
                            modelState = modelState,
                            onCheckModelUpdate = viewModel::checkModelUpdate,
                            onUpdateModel = { startAnalysis(true) },
                            onStartAnalysis = { startAnalysis(false) },
                            onPauseAnalysis = viewModel::pauseAnalysis,
                            onResetProgress = viewModel::resetProgress,
                            onBack = {
                                showSettings = false
                                openSettingsAtAnalysis = false
                            }
                        )
                        showTrash -> TrashScreen(
                            viewModel = viewModel,
                            onBack = { showTrash = false }
                        )
                        else -> SwipeScreen(
                            viewModel = viewModel,
                            onReselectPhotos = if (photoAccess == PhotoAccess.SELECTED) requestPhotos else null,
                            onOpenTrash = { showTrash = true },
                            onOpenSettings = {
                                openSettingsAtAnalysis = false
                                showSettings = true
                            },
                            onOpenAnalysis = {
                                openSettingsAtAnalysis = true
                                showSettings = true
                            }
                        )
                    }
                }
            }
        }
    }

    private fun onDeleteLaunchFailed() {
        viewModel.clearDeleteRequest()
        Toast.makeText(this, "Не удалось открыть подтверждение удаления. Попробуйте ещё раз.",
            Toast.LENGTH_LONG).show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAnalysisShortcut(intent)
    }

    private fun handleAnalysisShortcut(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_ANALYSIS, false) == true) {
            analysisShortcut++
            intent.removeExtra(EXTRA_OPEN_ANALYSIS)
        }
    }

    companion object {
        const val EXTRA_OPEN_ANALYSIS = "open_analysis"
    }
}

@Composable
internal fun PhotoPermissionScreen(onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "Доступ к фотографиям",
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "Чтобы разобрать галерею, разрешите SwipeClean просматривать фотографии. " +
                "Смахните вправо, чтобы оставить снимок, или влево, чтобы пометить его для удаления. " +
                "Удаление нужно подтвердить отдельно.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onRequest) {
            Text("Предоставить доступ")
        }
        TextButton(onClick = onOpenSettings) {
            Text("Открыть настройки приложения")
        }
    }
}
