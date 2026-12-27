package com.liquidtv.launcher.data

/**
 * Whose turn the microphone is, and what follows when a turn ends.
 *
 * Google's recognizer reports a session we closed ourselves as an error. Pressing the mic key while
 * Gemini was listening closed one session and opened the next; the first one's "error" was then taken
 * for a fault and the mic opened once more, which closed the second, and so on, twice a second until
 * Gemini was closed. Now only the current turn counts, and a turn is tried again at most twice.
 */
class MicTurns {
    /** [RETRY_NEW]: with a new connection to the speech service, the old one is no use any more. */
    enum class Next { RETRY, RETRY_NEW, USE_PARTIAL, LISTEN_ONCE_MORE, STOP }

    var current = 0
        private set
    private var failures = 0
    private var silences = 0

    /** A new turn; whatever the one before it still reports is for nobody. */
    fun begin(isRetry: Boolean, followUp: Boolean): Int {
        if (!isRetry) {
            failures = 0
            if (!followUp) silences = 0
        }
        return ++current
    }

    fun isCurrent(turn: Int) = turn == current

    /** The mic was closed on purpose, with no new turn. */
    fun drop() { current++ }

    /** A turn ended with words. */
    fun heard() {
        failures = 0
        silences = 0
    }

    /** [partial]: words were heard before the error. [typing]: the owner is writing a question instead. */
    fun afterError(code: Int, partial: Boolean, typing: Boolean): Next {
        // Not counted from zero when the mic opens: a session that opens and fails at once never came to an end.
        if (code in PASSING || code >= TOO_MANY_REQUESTS) {
            if (failures < 2) {
                failures++
                return if (code == SERVICE_LOST || failures == 2) Next.RETRY_NEW else Next.RETRY
            }
            return Next.STOP
        }
        if (code == NO_MATCH && partial) return Next.USE_PARTIAL
        if (isSilence(code) && silences < 1 && !typing) {
            silences++
            return Next.LISTEN_ONCE_MORE
        }
        return Next.STOP
    }

    companion object {
        // android.speech.SpeechRecognizer's codes.
        const val AUDIO = 3
        const val SERVER = 4
        const val CLIENT = 5
        const val SPEECH_TIMEOUT = 6
        const val NO_MATCH = 7
        const val BUSY = 8
        const val TOO_MANY_REQUESTS = 10
        const val SERVICE_LOST = 11
        private val PASSING = setOf(AUDIO, SERVER, CLIENT, BUSY)

        fun isSilence(code: Int) = code == NO_MATCH || code == SPEECH_TIMEOUT

        /** A busy recognizer is still closing the session before: it needs a little longer. */
        fun retryDelayMs(code: Int): Long = if (code == BUSY) 900L else 420L
    }
}
