package com.lightsticks.remote.preset

import android.util.Log
import com.lightsticks.remote.fleet.Stick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "PresetStore"

/** The saved presets, newest last. Changed on the main thread, written to `file` after each change. */
class PresetStore(private val file: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Saves run one at a time, in order. */
    private val io = Dispatchers.IO.limitedParallelism(1)

    private val _presets = MutableStateFlow(load())
    val presets: StateFlow<List<Preset>> = _presets.asStateFlow()

    fun save(sticks: Collection<Stick>, name: (Int) -> String): Preset {
        val list = _presets.value
        val preset = Preset.capture((list.maxOfOrNull { it.id } ?: 0) + 1, nextPresetName(list, name), sticks)
        update(list + preset)
        return preset
    }

    fun rename(id: Long, name: String) {
        val trimmed = name.trim().takeIf { it.isNotEmpty() } ?: return
        update(_presets.value.map { if (it.id == id) it.copy(name = trimmed) else it })
    }

    fun delete(id: Long) = update(_presets.value.filter { it.id != id })

    private fun update(list: List<Preset>) {
        _presets.value = list
        scope.launch {
            withContext(io) {
                runCatching {
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(PresetCodec.encode(list))
                    if (!tmp.renameTo(file)) error("rename failed")
                }.onFailure { Log.e(TAG, "cannot save presets", it) }
            }
        }
    }

    private fun load(): List<Preset> {
        if (!file.exists()) return emptyList()
        return try {
            PresetCodec.decode(file.readText())
        } catch (e: Exception) {
            // Keep the file for a human: the next save would overwrite it.
            val backup = File(file.parentFile, "presets.bad-${System.currentTimeMillis()}.json")
            Log.e(TAG, "cannot read presets, moved to ${backup.name}", e)
            file.renameTo(backup)
            emptyList()
        }
    }
}
