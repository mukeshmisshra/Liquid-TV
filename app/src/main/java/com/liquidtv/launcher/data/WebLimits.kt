package com.liquidtv.launcher.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Far more than any picture or list this app asks for, and far less than the TV's memory. */
internal const val MAX_DOWNLOAD_BYTES = 12 shl 20

/**
 * All of it, or null when it is more than [max] bytes. Logos come from hundreds of strangers' sites:
 * one endless file would use up the memory of a 1 GB TV and close the launcher.
 */
internal fun InputStream.readAtMost(max: Int = MAX_DOWNLOAD_BYTES): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > max) return null
        out.write(buf, 0, n)
    }
}

/** To about 10 km: enough for the weather, and it doesn't tell a weather site which house this is. */
internal fun coarse(degrees: Double): Double = Math.round(degrees * 10) / 10.0
