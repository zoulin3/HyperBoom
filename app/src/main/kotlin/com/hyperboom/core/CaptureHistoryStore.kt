package com.hyperboom.core

import android.content.Context
import android.util.AtomicFile
import com.hyperboom.capture.CaptureResult
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Process singleton. Initialization, JSON and AtomicFile IO all run on one worker;
 * callers only enqueue operations. The private no-backup directory is never exported.
 */
class CaptureHistoryStore private constructor(context: Context) {
    data class State(
        val ready: Boolean = false,
        val enabled: Boolean = false,
        val entries: List<CaptureHistoryEntry> = emptyList(),
        val error: String? = null,
    )

    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "capture-history").apply { isDaemon = true }
    }
    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()
    // Accessed exclusively on worker; even directory creation must stay off main.
    private val file by lazy { AtomicFile(File(appContext.noBackupFilesDir, "capture-history.json")) }

    init {
        worker.execute {
            mutableState.value = try {
                val json = file.openRead().bufferedReader(Charsets.UTF_8).use { reader ->
                    // Bound corrupt input too; allow worst-case JSON escaping for 200 × 32k chars.
                    val text = reader.readTextBounded(40 * 1024 * 1024)
                    JSONObject(text)
                }
                check(json.getInt("version") == 1)
                val array = json.getJSONArray("entries")
                val entries = buildList {
                    for (index in 0 until minOf(array.length(), CaptureHistoryPolicy.CAPACITY)) {
                        val item = array.getJSONObject(index)
                        add(CaptureHistoryEntry(
                            text = item.getString("text"),
                            capturedAt = item.getLong("capturedAt"),
                            source = item.getString("source"),
                            packageName = if (item.isNull("packageName")) null else item.getString("packageName"),
                            favorite = item.optBoolean("favorite", false),
                        ))
                    }
                }
                State(ready = true, enabled = json.optBoolean("enabled", false),
                    entries = CaptureHistoryPolicy.restore(entries))
            } catch (_: FileNotFoundException) {
                State(ready = true)
            } catch (_: Exception) {
                State(ready = true, error = "历史记录读取失败；记录已关闭")
            }
        }
    }

    /** Only a successful text result may enter this store; failure messages have no API here. */
    fun recordSuccess(result: CaptureResult) {
        if (result.kind != CaptureResult.Kind.TEXT || !CaptureHistoryPolicy.eligible(result.text)) return
        val entry = CaptureHistoryEntry(result.text, System.currentTimeMillis(), result.source.name, result.packageName)
        mutate { old -> old.copy(entries = CaptureHistoryPolicy.record(old.entries, entry, old.enabled)) }
    }

    fun setEnabled(enabled: Boolean) = mutate { it.copy(enabled = enabled) }
    fun setFavorite(text: String, favorite: Boolean) = mutate {
        it.copy(entries = CaptureHistoryPolicy.setFavorite(it.entries, text, favorite))
    }
    fun delete(text: String) = mutate { it.copy(entries = CaptureHistoryPolicy.delete(it.entries, text)) }
    fun clearNonFavorites() = mutate { it.copy(entries = CaptureHistoryPolicy.clearNonFavorites(it.entries)) }

    private fun mutate(transform: (State) -> State) {
        worker.execute {
            val old = mutableState.value
            val transformed = transform(old)
            if (transformed == old) return@execute
            val next = transformed.copy(error = null)
            try {
                persist(next)
                mutableState.value = next
            } catch (_: Exception) {
                // No text, package names or JSON are sent to logs or error reporting.
                mutableState.value = old.copy(error = "保存失败，请重试；本次更改未保存")
            }
        }
    }

    private fun persist(state: State) {
        val entries = JSONArray()
        state.entries.forEach { item ->
            entries.put(JSONObject().put("text", item.text).put("capturedAt", item.capturedAt)
                .put("source", item.source).put("packageName", item.packageName ?: JSONObject.NULL)
                .put("favorite", item.favorite))
        }
        val bytes = JSONObject().put("version", 1).put("enabled", state.enabled)
            .put("entries", entries).toString().toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun java.io.Reader.readTextBounded(limit: Int): String {
        val text = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            check(text.length + count <= limit)
            text.append(buffer, 0, count)
        }
        return text.toString()
    }

    companion object {
        @Volatile private var instance: CaptureHistoryStore? = null
        fun get(context: Context): CaptureHistoryStore = instance ?: synchronized(this) {
            instance ?: CaptureHistoryStore(context).also { instance = it }
        }
    }
}
