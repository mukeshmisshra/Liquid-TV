package com.liquidtv.launcher.data

import com.liquidtv.launcher.data.MicTurns.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicTurnsTest {
    @Test
    fun `the end of a session we closed ourselves is not a fault of the next one`() {
        val mic = MicTurns()
        val first = mic.begin(isRetry = false, followUp = true)
        val second = mic.begin(isRetry = false, followUp = false)
        assertFalse(mic.isCurrent(first))
        assertTrue(mic.isCurrent(second))
    }

    @Test
    fun `a mic closed on purpose has no turn`() {
        val mic = MicTurns()
        val turn = mic.begin(isRetry = false, followUp = false)
        mic.drop()
        assertFalse(mic.isCurrent(turn))
    }

    @Test
    fun `a session that opens and fails every time is tried twice, then stops`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = true)
        val seen = ArrayList<Next>()
        repeat(50) {
            val next = mic.afterError(MicTurns.CLIENT, partial = false, typing = false)
            seen += next
            if (next != Next.STOP) mic.begin(isRetry = true, followUp = true)
        }
        assertEquals(listOf(Next.RETRY, Next.RETRY_NEW), seen.take(2))
        assertTrue(seen.drop(2).all { it == Next.STOP })
    }

    @Test
    fun `a new question may be retried again`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = false)
        repeat(3) { mic.afterError(MicTurns.BUSY, partial = false, typing = false) }
        mic.begin(isRetry = false, followUp = false)
        assertEquals(Next.RETRY, mic.afterError(MicTurns.BUSY, partial = false, typing = false))
    }

    @Test
    fun `a lost service gets a new connection at once`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = false)
        assertEquals(Next.RETRY_NEW, mic.afterError(MicTurns.SERVICE_LOST, partial = false, typing = false))
    }

    @Test
    fun `a missing offline language keeps the connection it has`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = false)
        assertEquals(Next.RETRY, mic.afterError(13, partial = false, typing = false))
    }

    @Test
    fun `silence is listened to once more, and not while the owner types`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = false)
        assertEquals(Next.STOP, mic.afterError(MicTurns.SPEECH_TIMEOUT, partial = false, typing = true))
        assertEquals(Next.LISTEN_ONCE_MORE, mic.afterError(MicTurns.NO_MATCH, partial = false, typing = false))
        mic.begin(isRetry = true, followUp = false)
        assertEquals(Next.STOP, mic.afterError(MicTurns.NO_MATCH, partial = false, typing = false))
    }

    @Test
    fun `words heard before the error are used`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = false)
        assertEquals(Next.USE_PARTIAL, mic.afterError(MicTurns.NO_MATCH, partial = true, typing = false))
    }

    @Test
    fun `no internet or no permission is not tried again`() {
        val mic = MicTurns()
        mic.begin(isRetry = false, followUp = false)
        for (code in listOf(1, 2, 9)) assertEquals(Next.STOP, mic.afterError(code, partial = false, typing = false))
    }
}
