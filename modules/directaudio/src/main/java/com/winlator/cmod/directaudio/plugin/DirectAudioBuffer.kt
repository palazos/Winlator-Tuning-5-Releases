package com.winlator.cmod.directaudio.plugin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Bannerlator's Direct Audio buffer ladder. Totals add Android's mixer, about 21 ms.
 * Named presets always use low-latency mode. The running driver reads PERF, ADAPTIVE,
 * and exactly one of BF or MS.
 */
internal object DirectAudioBuffer {
    private const val PREFIX = "BANNER_AUDIO_DIRECT_"
    private val OWNED = listOf("PRESET", "PERF", "ADAPTIVE", "LAT", "BF", "MBF")
    private const val ANDROID_OUTPUT_MS = 21

    private data class Rung(val id: String, val label: String, val frames: Int, val ms: Int)

    private val rungs = listOf(
        Rung("low", "Low latency", 192, 4),
        Rung("auto", "Auto", 576, 12),
        Rung("balanced", "Balanced", 1248, 26),
        Rung("stable", "Stable", 3000, 63),
    )

    private data class Choice(
        val preset: String,
        val perf: Int,
        val adaptive: Boolean,
        val frames: Int,
        val maxFrames: Int,
        val ms: Int,
    )

    fun launchKeys(env: String): Map<String, String> = driverKeys(resolve(env))

    fun mailbox(env: String): String = mailboxText(resolve(env))

    fun merge(writeEnv: String, preset: String, adaptive: Boolean, ms: Int): String {
        val choice = choice(preset, adaptive, ms)
        val owned = OWNED.map { "$PREFIX$it=" }.toSet()
        val kept = writeEnv.split(' ').filter { token ->
            token.isNotBlank() && owned.none { token.startsWith(it) }
        }
        val written = mutableListOf(
            "${PREFIX}PRESET=${choice.preset}",
            "${PREFIX}PERF=${choice.perf}",
            "${PREFIX}ADAPTIVE=${if (choice.adaptive) 1 else 0}",
            "${PREFIX}LAT=${choice.ms}",
        )
        if (choice.frames > 0) written.add("${PREFIX}BF=${choice.frames}")
        if (choice.maxFrames > 0) written.add("${PREFIX}MBF=${choice.maxFrames}")
        return (kept + written).joinToString(" ")
    }

    @Composable
    fun Panel(readEnv: String, writeEnv: String, persist: Boolean, onApply: (String) -> Unit) {
        val initial = resolve(readEnv)
        var preset by remember(readEnv) { mutableStateOf(initial.preset) }
        var adaptive by remember(readEnv) { mutableStateOf(initial.adaptive) }
        var ms by remember(readEnv) { mutableIntStateOf(initial.ms.coerceIn(4, 80)) }
        Column(Modifier.fillMaxWidth()) {
            Text("Buffer", style = MaterialTheme.typography.titleMedium)
            Text(
                "A larger buffer hides crackle and adds delay.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            rungs.forEach { rung ->
                Row(
                    Modifier.fillMaxWidth().clickable { preset = rung.id },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = preset == rung.id, onClick = { preset = rung.id })
                    Column(Modifier.weight(1f)) {
                        Text(rung.label)
                        Text(
                            "About ${rung.ms + ANDROID_OUTPUT_MS} ms",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().clickable { preset = "custom" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = preset == "custom", onClick = { preset = "custom" })
                Text("Custom")
            }
            if (preset == "custom") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp)) {
                    Text("Buffer", modifier = Modifier.weight(1f))
                    Text("$ms ms")
                }
                Slider(
                    value = ms.toFloat(),
                    onValueChange = { ms = it.roundToInt().coerceIn(4, 80) },
                    valueRange = 4f..80f,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Grow the buffer if it crackles", modifier = Modifier.weight(1f))
                    Switch(checked = adaptive, onCheckedChange = { adaptive = it })
                }
            }
            if (!persist) {
                Text(
                    "Applies until you leave the game.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            TextButton(
                onClick = { onApply(merge(writeEnv, preset, adaptive, ms)) },
                modifier = Modifier.align(Alignment.End),
            ) { Text("Apply") }
        }
    }

    private fun resolve(env: String): Choice {
        val values = values(env)
        val preset = values["PRESET"] ?: "auto"
        return if (preset == "custom") {
            val perf = (values["PERF"]?.toIntOrNull() ?: 1).let { if (it == 2) 1 else it }
            Choice(
                preset = "custom",
                perf = perf,
                adaptive = values["ADAPTIVE"] != "0",
                frames = values["BF"]?.toIntOrNull() ?: 0,
                maxFrames = values["MBF"]?.toIntOrNull() ?: 0,
                ms = values["LAT"]?.toIntOrNull() ?: 12,
            )
        } else {
            choice(preset, adaptive = true, ms = 12)
        }
    }

    private fun choice(preset: String, adaptive: Boolean, ms: Int): Choice {
        val rung = rungs.firstOrNull { it.id == preset }
        return if (rung != null) {
            Choice(rung.id, perf = 1, adaptive = true, frames = rung.frames, maxFrames = 0, ms = rung.ms)
        } else {
            Choice("custom", perf = 1, adaptive = adaptive, frames = 0, maxFrames = 0, ms = ms.coerceIn(4, 80))
        }
    }

    private fun driverKeys(choice: Choice): Map<String, String> {
        val keys = linkedMapOf(
            "${PREFIX}PERF" to choice.perf.toString(),
            "${PREFIX}ADAPTIVE" to if (choice.adaptive) "1" else "0",
        )
        if (choice.frames > 0) keys["${PREFIX}BF"] = choice.frames.toString()
        else if (choice.ms > 0) keys["${PREFIX}MS"] = choice.ms.toString()
        if (choice.maxFrames > 0) keys["${PREFIX}MBF"] = choice.maxFrames.toString()
        return keys
    }

    private fun mailboxText(choice: Choice): String {
        val ms = if (choice.frames > 0) (choice.frames * 1000 + 47999) / 48000 else choice.ms
        val text = StringBuilder()
        if (ms > 0) text.append("MS=").append(ms).append('\n')
        if (choice.maxFrames > 0) {
            text.append("MAXMS=").append((choice.maxFrames * 1000 + 47999) / 48000).append('\n')
        }
        text.append("PERF=").append(choice.perf).append('\n')
        return text.toString()
    }

    private fun values(env: String): Map<String, String> = env.split(' ')
        .mapNotNull { token ->
            val eq = token.indexOf('=')
            if (eq <= 0 || !token.startsWith(PREFIX)) null
            else token.substring(PREFIX.length, eq) to token.substring(eq + 1)
        }
        .toMap()
}
