package com.example.feature.screenintelligence

import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.ai.LlmProvider
import com.example.core.ai.ScreenAnalysisResult
import com.example.data.model.AiModelOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenIntelligenceScreen(
    llmProvider: LlmProvider,
    onSuggestedAction: (String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val captureState by ScreenCaptureBridge.state.collectAsStateWithLifecycle()

    var question by remember { mutableStateOf("Explain what is on my screen and suggest next actions.") }
    var isAnalyzing by remember { mutableStateOf(false) }
    var analysis by remember { mutableStateOf<ScreenAnalysisResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            analysis = null
            errorMsg = null
            ScreenCaptureBridge.requestSingleCapture(context, result.resultCode, result.data!!)
        } else {
            errorMsg = "Screen capture consent was cancelled."
        }
    }

    val capturedBitmap = (captureState as? CaptureState.Captured)?.bitmap

    LaunchedEffect(captureState) {
        if (captureState is CaptureState.Captured && analysis == null && !isAnalyzing) {
            val bitmap = (captureState as CaptureState.Captured).bitmap
            isAnalyzing = true
            errorMsg = null
            try {
                analysis = llmProvider.analyzeScreen(
                    bitmap = bitmap,
                    userQuestion = question,
                    modelId = AiModelOption.GEMINI_FLASH.modelId
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMsg = e.localizedMessage ?: "Screen analysis failed."
            } finally {
                isAnalyzing = false
            }
        } else if (captureState is CaptureState.Error) {
            errorMsg = (captureState as CaptureState.Error).message
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.screen_intel_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("screen_intel_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (capturedBitmap != null) {
                        IconButton(
                            onClick = {
                                ScreenCaptureBridge.clearCapture()
                                analysis = null
                                errorMsg = null
                            },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear capture")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.PrivacyTip,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "One-shot consent only: JARVIS captures a single frame after you approve Android's screen-share prompt, immediately stops projection, and never records in the background.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text("What should JARVIS look for?") },
                minLines = 2,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().testTag("screen_intel_question_input")
            )

            Button(
                onClick = {
                    val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    if (manager == null) {
                        errorMsg = "MediaProjection is unavailable on this device."
                    } else {
                        mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
                    }
                },
                enabled = captureState !is CaptureState.Capturing && !isAnalyzing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("capture_screen_button")
            ) {
                Icon(Icons.Rounded.ScreenshotMonitor, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        captureState is CaptureState.Capturing -> "Capturing frame..."
                        isAnalyzing -> "Analyzing with Gemini..."
                        else -> "Capture & Analyze Screen"
                    }
                )
            }

            errorMsg?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (capturedBitmap != null) {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("CAPTURED SNAPSHOT (IN-MEMORY ONLY)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Image(
                            bitmap = capturedBitmap.asImageBitmap(),
                            contentDescription = "Captured screen snapshot",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                        if (!isAnalyzing) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        isAnalyzing = true
                                        errorMsg = null
                                        try {
                                            analysis = llmProvider.analyzeScreen(
                                                bitmap = capturedBitmap,
                                                userQuestion = question,
                                                modelId = AiModelOption.GEMINI_FLASH.modelId
                                            )
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            errorMsg = e.localizedMessage ?: "Re-analysis failed."
                                        } finally {
                                            isAnalyzing = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Re-analyze Snapshot")
                            }
                        }
                    }
                }
            }

            if (isAnalyzing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            analysis?.let { result ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("EXPLANATION", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(result.summary, style = MaterialTheme.typography.bodyLarge)

                        if (result.extractedText.isNotBlank()) {
                            HorizontalDivider()
                            Text("EXTRACTED TEXT (OCR)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(result.extractedText, style = MaterialTheme.typography.bodySmall)
                        }

                        if (result.uiElements.isNotEmpty()) {
                            HorizontalDivider()
                            Text("DETECTED UI ELEMENTS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(result.uiElements.joinToString(" • "), style = MaterialTheme.typography.bodySmall)
                        }

                        if (result.suggestedActions.isNotEmpty()) {
                            HorizontalDivider()
                            Text("SUGGESTED NEXT ACTIONS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            result.suggestedActions.forEach { action ->
                                OutlinedButton(
                                    onClick = { onSuggestedAction(action) },
                                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                                ) {
                                    Text(action)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
