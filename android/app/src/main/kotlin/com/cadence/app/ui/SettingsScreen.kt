@file:Suppress("MemberVisibilityCanBePrivate", "EXPERIMENTAL_FEATURE_WARNING", "OVERRIDE_BY_INLINE")

package com.cadence.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cadence.app.CadenceApp
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PREFERENCES_FILE = "com.cadence.app.prefs"

private val AUDIO_QUALITIES = listOf("low", "medium", "high", "lossless")

/**
 * Settings tab: controls for all [AppSettings] knobs plus the 6 new player/UX settings.
 * Theme change takes effect immediately — MainActivity reads prefs on recomposition.
 */
@Composable
fun SettingsScreen(
    app: CadenceApp,
    snackbarHostState: SnackbarHostState,
    onThemeModeChange: (String) -> Unit = {},
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember {
        context.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
    }
    var settings by remember { mutableStateOf(SettingsStore.load(prefs)) }
    var showSaved by remember { mutableStateOf(false) }
    var themeMode by remember { mutableStateOf(SettingsStore.load(prefs).themeMode) }

    // Theme mode change callback — updates MainActivity theme immediately
    fun onThemeModeChange(newMode: String) {
        val editor = prefs.edit()
        settings = settings.copy(themeMode = newMode)
        SettingsStore.save(editor, settings)
        editor.apply()
        themeMode = newMode
        onThemeModeChange(newMode)
        scope.launch {
            snackbarHostState.showSnackbar("Theme changed to $newMode")
        }
    }

    fun persist(new: AppSettings) {
        settings = new
        val editor = prefs.edit()
        SettingsStore.save(editor, new)
        editor.apply()
        showSaved = true
    }

    LaunchedEffect(showSaved) {
        if (showSaved) {
            delay(2500L)
            showSaved = false
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 16.dp,
            vertical = 16.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (onClose != null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close settings")
                    }
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item {
            SectionHeader("Model")
        }
        item {
            SettingsCard {
                SettingSliderRow(
                    label = "Model temperature",
                    value = settings.modelTemperature
                ) { persist(settings.copy(modelTemperature = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSliderRow(
                    label = "Novelty weight",
                    value = settings.noveltyWeight
                ) { persist(settings.copy(noveltyWeight = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSliderRow(
                    label = "Freshness weight",
                    value = settings.freshnessWeight
                ) { persist(settings.copy(freshnessWeight = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSliderRow(
                    label = "Diversity weight",
                    value = settings.diversityWeight
                ) { persist(settings.copy(diversityWeight = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }

        item {
            SectionHeader("Playback & queue")
        }
        item {
            SettingsCard {
                SettingStepperRow(
                    label = "Max consecutive errors",
                    subtitle = "Give up after this many stream failures",
                    value = settings.maxConsecutiveErrors,
                    min = 0,
                    max = 8
                ) { persist(settings.copy(maxConsecutiveErrors = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Resolution retries",
                    subtitle = "Extra URL resolution attempts per track",
                    value = settings.resolutionRetryCount,
                    min = 0,
                    max = 8
                ) { persist(settings.copy(resolutionRetryCount = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Stream cache TTL",
                    subtitle = "Minutes to keep resolved stream URLs",
                    value = settings.streamCacheTtlMinutes,
                    min = 0,
                    max = 120
                ) { persist(settings.copy(streamCacheTtlMinutes = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Queue lookahead",
                    subtitle = "Tracks ranked ahead of the current one",
                    value = settings.queueLookahead,
                    min = 0,
                    max = 20
                ) { persist(settings.copy(queueLookahead = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingStepperRow(
                    label = "Sleep timer minutes",
                    subtitle = "0 = off; sets timer when selected",
                    value = settings.sleepTimerMinutes,
                    min = 0,
                    max = 60
                ) { persist(settings.copy(sleepTimerMinutes = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }

        item {
            SectionHeader("General")
        }
        item {
            SettingsCard {
                // Theme mode segment buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Theme", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ThemeChip(
                        selected = themeMode == "system",
                        onSelect = { onThemeModeChange("system") },
                        label = { Text("System") }
                    )
                    ThemeChip(
                        selected = themeMode == "light",
                        onSelect = { onThemeModeChange("light") },
                        label = { Text("Light") }
                    )
                    ThemeChip(
                        selected = themeMode == "dark",
                        onSelect = { onThemeModeChange("dark") },
                        label = { Text("Dark") }
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Auto queue",
                    subtitle = "Keep the queue filled with fresh picks",
                    checked = settings.autoQueueEnabled
                ) { persist(settings.copy(autoQueueEnabled = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Local first",
                    subtitle = "Prefer local files over online streams",
                    checked = settings.localFirst
                ) { persist(settings.copy(localFirst = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingSwitchRow(
                    label = "Lock screen controls",
                    subtitle = "Show playback controls on the lock screen",
                    checked = settings.enableLockScreenControls
                ) { persist(settings.copy(enableLockScreenControls = it)) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingQualityRow(selected = settings.audioQuality) {
                    persist(settings.copy(audioQuality = it))
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        persist(AppSettings())
                        scope.launch {
                            snackbarHostState.showSnackbar("Settings reset to defaults")
                        }
                    }
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Reset to defaults")
                }
                if (showSaved) {
                    Spacer(Modifier.size(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = "Saved",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
    }
}

/** Uppercase-style section heading used above each settings card. */
@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
}

/** Tonal card wrapper for a group of related settings rows. */
@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            content()
        }
    }
}

/** 0..1 slider row with a live value readout. */
@Composable
private fun SettingSliderRow(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = String.format("%.2f", value),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f
        )
    }
}

/** Minus/plus stepper row bounded by [min] and [max]. */
@Composable
private fun SettingStepperRow(
    label: String,
    subtitle: String,
    value: Int,
    min: Int,
    max: Int,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(8.dp))
        FilledTonalButton(
            onClick = { onChange((value - 1).coerceAtLeast(min)) },
            enabled = value > min
        ) {
            Text(
                text = "−",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
        Spacer(Modifier.size(8.dp))
        Text(
            text = "$value",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.width(40.dp),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.size(8.dp))
        FilledTonalButton(
            onClick = { onChange((value + 1).coerceAtMost(max)) },
            enabled = value < max
        ) {
            Text(
                text = "+",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

/** Described toggle row. */
@Composable
private fun SettingSwitchRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** FilterChip selector for the audio quality string. */
@Composable
private fun SettingQualityRow(
    selected: String,
    onSelect: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Text(
            text = "Audio quality",
            style = MaterialTheme.typography.titleSmall
        )
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AUDIO_QUALITIES.forEach { quality ->
                FilterChip(
                    selected = quality == selected,
                    onClick = { onSelect(quality) },
                    label = { Text(quality) }
                )
            }
        }
    }
}

/** Chip for theme mode selection. */
@Composable
private fun ThemeChip(selected: Boolean, onSelect: () -> Unit, label: @Composable () -> Unit) {
    androidx.compose.material3.FilterChip(
        selected = selected,
        onClick = onSelect,
        label = label
    )
}
