package com.liquidtv.launcher.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * The agents' memory files (brain, team, notebook, bug history), kept in memory and written safely.
 *
 * Each file used to be read from storage on every question and rewritten after every small change, a
 * few dozen times per cycle; two of them were written in place, so pulling the TV's plug mid-write
 * could wipe what the agents had learned. Now a file is read once, changes are written together a few
 * seconds later, and always to a new file that then replaces the old one.
 *
 * Callers guard their own [JSONObject] with their own lock; [save] takes a text copy, so the writer
 * never sees a half-changed object.
 */
internal object AgentStore {

    private const val TAG = "LiquidTV_AgentStore"
    private const val WRITE_DELAY_MS = 3_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val roots = HashMap<String, JSONObject>()
    private val waiting = LinkedHashMap<String, String>()
    private val writeLock = Any()
    private var writer: Job? = null

    fun load(dir: File, name: String): JSONObject {
        val file = File(dir, name)
        return synchronized(roots) { roots.getOrPut(file.path) { read(file) } }
    }

    fun save(dir: File, name: String, root: JSONObject) {
        val path = File(dir, name).path
        val text = root.toString()
        synchronized(roots) {
            roots[path] = root
            waiting[path] = text
            if (writer == null) writer = scope.launch { writeUntilDone() }
        }
    }

    private suspend fun writeUntilDone() {
        while (true) {
            delay(WRITE_DELAY_MS)
            flush()
            synchronized(roots) {
                if (waiting.isEmpty()) {
                    writer = null
                    return
                }
            }
        }
    }

    /** Writes everything waiting right now (end of a cycle). */
    fun flush() = synchronized(writeLock) {
        val batch = synchronized(roots) { waiting.toMap().also { waiting.clear() } }
        batch.forEach { (path, text) -> write(File(path), text) }
    }

    /** Forgets the in-memory copies, as after a restart (tests). */
    fun forget() = synchronized(roots) { roots.clear() }

    private fun read(file: File): JSONObject {
        if (!file.exists()) return JSONObject()
        return try {
            JSONObject(file.readText())
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun write(file: File, text: String) {
        try {
            val tmp = File(file.path + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) file.writeText(text)
        } catch (e: Exception) {
            Log.w(TAG, "Could not save ${file.name}: ${e.message}")
        }
    }
}
