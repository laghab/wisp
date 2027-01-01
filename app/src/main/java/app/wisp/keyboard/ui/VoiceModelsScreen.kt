package app.wisp.keyboard.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.wisp.keyboard.kbd.Icons
import app.wisp.keyboard.voice.GroqSettings

/**
 * Groq Dictation settings screen, pre-seeded with the curated FlowDictate setup.
 * Replaces the heavy local ONNX model downloader with a single encrypted API key.
 */
@Composable
fun VoiceModelsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var hasKey by remember { mutableStateOf(GroqSettings.hasKey(context)) }
    var keyDraft by remember { mutableStateOf("") }
    var whisperModel by remember { mutableStateOf(GroqSettings.whisperModel(context)) }
    var llmModel by remember { mutableStateOf(GroqSettings.llmModel(context)) }
    var language by remember { mutableStateOf(GroqSettings.language(context)) }
    var enableCleanup by remember { mutableStateOf(GroqSettings.enableCleanup(context)) }
    var appRules by remember { mutableStateOf(GroqSettings.appRulesEnabled(context)) }
    var sounds by remember { mutableStateOf(GroqSettings.dictationSounds(context)) }
    var whisperPrompt by remember { mutableStateOf(GroqSettings.whisperPrompt(context)) }
    var systemPrompt by remember { mutableStateOf(GroqSettings.systemPrompt(context)) }

    val stats = remember { app.wisp.keyboard.voice.DictationStats.summary(context) }

    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("Dictation insights", Icons.Icon.BOLT) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InsightBox("${stats.totalWords}", "words\ndictated", Modifier.weight(1f).fillMaxHeight())
                InsightBox(if (stats.avgWpm > 0) "${stats.avgWpm}" else "—", "avg\nWPM", Modifier.weight(1f).fillMaxHeight())
                InsightBox("${stats.minutesSaved}m", "saved\nvs typing", Modifier.weight(1f).fillMaxHeight())
                InsightBox("${stats.streakDays}d", "daily\nstreak", Modifier.weight(1f).fillMaxHeight())
            }
        }

        Section("Groq API key", Icons.Icon.LOCK) {
            Text(
                if (hasKey) "Key saved and encrypted with Android Keystore. Powers both Dictation and AI Rewrite. Left out of backups."
                else "Fast cloud dictation with Groq Whisper — no 100+ MB local model, minimal battery use.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (hasKey) "Groq API key (saved; enter to replace)" else "Groq API key (gsk_…)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        GroqSettings.setKey(context, keyDraft)
                        keyDraft = ""
                        hasKey = GroqSettings.hasKey(context)
                    },
                    enabled = keyDraft.isNotBlank(),
                ) { Text("Save key") }
                if (hasKey) {
                    TextButton(onClick = {
                        GroqSettings.setKey(context, "")
                        hasKey = false
                    }) { Text("Remove key") }
                }
            }
        }

        Section("Transcription", Icons.Icon.SPARKLE) {
            ChoiceRow("Whisper model", GroqSettings.WHISPER_MODELS, whisperModel) {
                whisperModel = it
                GroqSettings.setWhisperModel(context, it)
            }
            ChoiceRow("Language", GroqSettings.LANGUAGES, language) {
                language = it
                GroqSettings.setLanguage(context, it)
            }
            SwitchRow(
                title = "Dictation chimes",
                subtitle = "Subtle start, stop, and error tones synthesized locally",
                checked = sounds,
            ) {
                sounds = it
                GroqSettings.setDictationSounds(context, it)
            }
            Text(
                "Audio is compressed to Ogg/Opus (~24 kbps) on Android 10+ and silence is skipped automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Section("FlowDictate cleanup", Icons.Icon.PEN) {
            SwitchRow(
                title = "Smart transcript cleanup",
                subtitle = "Fixes grammar, punctuation, homophones, filler words, and self-corrections without rewriting",
                checked = enableCleanup,
            ) {
                enableCleanup = it
                GroqSettings.setEnableCleanup(context, it)
            }
            if (enableCleanup) {
                ChoiceRow("Cleanup model", GroqSettings.LLM_MODELS, llmModel) {
                    llmModel = it
                    GroqSettings.setLlmModel(context, it)
                }
            }
            SwitchRow(
                title = "App-aware profiles",
                subtitle = "Coding/AI apps use strict prompt rules; chat apps stay casual; terminals stay raw",
                checked = appRules,
            ) {
                appRules = it
                GroqSettings.setAppRulesEnabled(context, it)
            }
        }

        Section("Prompts", Icons.Icon.SLIDERS) {
            Text(
                "Pre-seeded from your curated FlowDictate config. Leave blank to restore defaults.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = whisperPrompt,
                onValueChange = {
                    whisperPrompt = it
                    GroqSettings.setWhisperPrompt(context, it)
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Vocabulary prompt (Whisper)") },
                minLines = 2,
            )
            OutlinedTextField(
                value = systemPrompt,
                onValueChange = {
                    systemPrompt = it
                    GroqSettings.setSystemPrompt(context, it)
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Cleanup system prompt") },
                minLines = 4,
            )
            TextButton(onClick = {
                whisperPrompt = GroqSettings.DEFAULT_WHISPER_PROMPT
                systemPrompt = GroqSettings.DEFAULT_SYSTEM_PROMPT
                GroqSettings.setWhisperPrompt(context, "")
                GroqSettings.setSystemPrompt(context, "")
            }) { Text("Reset to FlowDictate defaults") }
        }
    }
}

@Composable
private fun InsightBox(value: String, caption: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
