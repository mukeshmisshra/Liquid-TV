package com.liquidtv.launcher.data

import java.io.File

/** Saves a file whole or not at all. */
object WholeFile {

    /**
     * Writes [bytes] beside [file] and puts them in its place once all of them are there. Written
     * straight into it, a picture cut off by a full storage or a closed app stayed as half a picture.
     */
    fun save(file: File, bytes: ByteArray): Boolean {
        var part: File? = null
        return try {
            part = File.createTempFile("part", ".tmp", file.parentFile)
            part.writeBytes(bytes)
            part.renameTo(file)
        } catch (_: Exception) {
            false
        } finally {
            // Gone already when it took its place.
            part?.delete()
        }
    }
}
