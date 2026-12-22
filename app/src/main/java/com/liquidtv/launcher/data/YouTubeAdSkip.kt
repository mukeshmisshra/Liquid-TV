package com.liquidtv.launcher.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * Presses "Skip" on YouTube's ads as soon as YouTube allows it.
 *
 * The YouTube TV app draws its screen in a web engine and shows accessibility services no text, so the
 * button can't be found on screen (the first version of this feature looked for it and never skipped an
 * ad). Instead LiquidTV joins YouTube the way a phone does as a remote: YouTube then says when an ad
 * plays and when its Skip button is on, and takes the skip command. Ads without a Skip button play on.
 *
 * Joining needs no code from the owner: the first time YouTube is on screen, LiquidTV hands it a code of
 * its own ([joinLink]; what is playing plays on) and YouTube answers with this TV's screen id, which stays
 * on the TV. LiquidTV is connected only while YouTube is on screen.
 */
object YouTubeAdSkip {

    const val YOUTUBE = "com.google.android.youtube.tv"
    private const val TAG = "LiquidTV_AdSkip"
    private const val API = "https://www.youtube.com/api/lounge"
    private const val PREFS = "youtube_ad_skip"
    /** YouTube is left to open in peace before it is joined. */
    private const val JOIN_AFTER_MS = 8_000L
    private const val JOIN_WAIT_MS = 60_000L
    /** YouTube sends a sign of life about every half minute. */
    private const val READ_TIMEOUT_MS = 75_000
    private const val AGAIN_MS = 1_500L

    // ---------- what YouTube says (unit-tested) ----------

    /** [playing]: an ad is on; [canSkip]: its Skip button is on. */
    data class Ad(val playing: Boolean, val canSkip: Boolean)

    /** One event (`["name", {…}]`) as news about an ad, or null when it is about something else. */
    fun adNews(event: JSONArray): Ad? {
        val name = event.optString(0)
        if (name != "adPlaying" && name != "onAdStateChange") return null
        val d = event.optJSONObject(1) ?: return null
        // adState: -1 starting, 1 playing, 2 paused, 0 over.
        val playing = d.optString("adState") != "0"
        return Ad(playing, playing && d.optString("isSkipEnabled") == "true")
    }

    /**
     * The next message: a line with a length, then the JSON it belongs to, over one or more lines.
     * Read until the JSON is whole, as the length counts characters differently from Java for some
     * scripts. Null at the end of the stream.
     */
    fun nextMessage(r: BufferedReader): JSONArray? {
        while (true) {
            val head = r.readLine() ?: return null
            if (head.isBlank() || !head.trim().all { it.isDigit() }) continue
            val sb = StringBuilder()
            while (sb.length < 1_000_000) {
                sb.append(r.readLine() ?: return null).append('\n')
                if (!sb.trimEnd().endsWith("]")) continue
                try {
                    return JSONArray(sb.toString())
                } catch (_: org.json.JSONException) {
                }
            }
        }
    }

    /** YouTube's start page with a joining code: links the TV to the code and changes nothing on screen. */
    fun joinLink(code: String) = "https://www.youtube.com/tv?pairingCode=$code&theme=cl"

    /** Wait before trying again after [failures] in a row. */
    fun retryDelayMs(failures: Int): Long = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000)[(failures - 1).coerceIn(0, 4)]

    // ---------- settings ----------

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", true)
    fun isJoined(c: Context) = !prefs(c).getString("screen", null).isNullOrBlank()
    fun skippedCount(c: Context) = prefs(c).getInt("skipped", 0)

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("enabled", on).apply()
        update(c)
    }

    // ---------- joining ----------

    @Volatile private var joiner: Thread? = null

    /** Once per opening of YouTube until it works. */
    private fun startJoining(c: Context) {
        if (joiner?.isAlive == true) return
        joiner = Thread({
            try {
                join(c)
            } catch (_: InterruptedException) {
            }
        }, "yt-join").apply { isDaemon = true; start() }
    }

    private fun join(c: Context) {
        Thread.sleep(JOIN_AFTER_MS)
        if (!inFront || !isEnabled(c)) return
        val code = UUID.randomUUID().toString()
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(joinLink(code))).setPackage(YOUTUBE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.i(TAG, "YouTube did not take the joining code: ${e.javaClass.simpleName}")
            return
        }
        val end = System.currentTimeMillis() + JOIN_WAIT_MS
        while (System.currentTimeMillis() < end) {
            Thread.sleep(3_000)
            val id = try {
                JSONObject(post("$API/pairing/get_screen", mapOf("pairing_code" to code)))
                    .optJSONObject("screen")?.optString("screenId").orEmpty()
            } catch (_: IOException) {
                "" // not known yet (404), or no internet: ask again
            } catch (_: org.json.JSONException) {
                ""
            }
            if (id.isNotBlank()) {
                prefs(c).edit().putString("screen", id).apply()
                Log.i(TAG, "joined YouTube on this TV")
                update(c)
                return
            }
        }
        Log.i(TAG, "YouTube did not answer the joining code; trying again next time it is opened")
    }

    // ---------- connection ----------

    @Volatile private var inFront = false
    @Volatile private var worker: Worker? = null

    /** The app on screen changed (remote-button service). */
    fun onApp(c: Context, pkg: String?) {
        val front = pkg == YOUTUBE
        if (front == inFront) return
        inFront = front
        update(c)
    }

    /** The TV's screen went on or off: no connection while it sleeps. */
    fun onScreen(c: Context) = update(c)

    @Synchronized
    private fun update(c: Context) {
        val app = c.applicationContext
        val screenOn = (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
        val watching = inFront && screenOn && isEnabled(app)
        if (watching && !isJoined(app)) startJoining(app)
        val wanted = watching && isJoined(app)
        val w = worker
        if (wanted && (w == null || !w.isAlive)) {
            worker = Worker(app).also { it.start() }
        } else if (!wanted && w != null) {
            worker = null
            w.finish()
        }
    }

    private class Worker(private val c: Context) : Thread("yt-ad-skip") {
        init { isDaemon = true }

        @Volatile private var running = true
        @Volatile private var line: HttpURLConnection? = null
        private var token = ""
        private var sid = ""
        private var gsession = ""
        private var lastId = 0
        private var request = 1
        private var offset = 0
        private var lastSkipMs = 0L
        private var counted = false

        fun finish() {
            running = false
            interrupt()
            val conn = line
            // Closing a connection is network work: never on the caller's (main) thread.
            Thread({
                try { conn?.disconnect() } catch (_: Exception) { }
                if (sid.isNotBlank()) try {
                    post(bindUrl("RID" to "${++request}", "CVER" to "1"),
                        mapOf("TYPE" to "terminate", "ui" to "", "clientDisconnectReason" to "MDX_SESSION_DISCONNECT_REASON_DISCONNECTED_BY_USER"))
                } catch (_: Exception) { }
            }, "yt-ad-skip-end").apply { isDaemon = true }.start()
        }

        override fun run() {
            var failures = 0
            while (running) {
                try {
                    if (!connect()) return
                    while (running) {
                        val from = System.currentTimeMillis()
                        listen()
                        failures = 0
                        if (System.currentTimeMillis() - from < 1_000) sleep(1_000)
                    }
                } catch (_: InterruptedException) {
                    return
                } catch (e: Exception) {
                    if (!running) return
                    failures++
                    Log.i(TAG, "connection lost (${e.javaClass.simpleName}), try $failures")
                    try { sleep(retryDelayMs(failures)) } catch (_: InterruptedException) { return }
                }
            }
        }

        /** False: YouTube no longer knows this screen; the next time it is opened it is joined again. */
        private fun connect(): Boolean {
            val screen = prefs(c).getString("screen", null) ?: return false
            val screens = JSONObject(post("$API/pairing/get_lounge_token_batch", mapOf("screen_ids" to screen))).optJSONArray("screens")
            token = screens?.optJSONObject(0)?.optString("loungeToken").orEmpty()
            if (token.isBlank()) {
                prefs(c).edit().remove("screen").apply()
                return false
            }
            sid = ""; gsession = ""; lastId = 0; request = 1; offset = 0
            val hello = mapOf(
                "app" to "web", "mdx-version" to "3", "name" to "LiquidTV", "id" to deviceId(), "device" to "REMOTE_CONTROL",
                "capabilities" to "que,dsdtr,atp", "magnaKey" to "cloudPairedDevice", "ui" to "false", "theme" to "cl", "loungeIdToken" to token
            )
            stream("$API/bc/bind?RID=1&VER=8&CVER=1&auth_failure_option=send_error", hello)
            if (sid.isBlank() || gsession.isBlank()) throw IOException("no session")
            Log.i(TAG, "connected to YouTube")
            return true
        }

        private fun listen() = stream(bindUrl("RID" to "rpc", "CI" to "0", "TYPE" to "xmlhttp"), null)

        private fun stream(url: String, body: Map<String, String>?) {
            val conn = send(url, body, READ_TIMEOUT_MS)
            line = conn
            try {
                if (conn.responseCode != 200) throw IOException("answer ${conn.responseCode}")
                conn.inputStream.bufferedReader().use { r ->
                    while (running) {
                        val msg = nextMessage(r) ?: break
                        for (i in 0 until msg.length()) {
                            val item = msg.optJSONArray(i) ?: continue
                            lastId = item.optInt(0, lastId)
                            item.optJSONArray(1)?.let { onEvent(it) }
                        }
                    }
                }
            } finally {
                line = null
                conn.disconnect()
            }
        }

        private fun onEvent(e: JSONArray) {
            when (e.optString(0)) {
                "c" -> sid = e.optString(1)
                "S" -> gsession = e.optString(1)
            }
            val ad = adNews(e) ?: return
            if (e.optString(0) == "adPlaying") counted = false
            val now = System.currentTimeMillis()
            if (!ad.canSkip || now - lastSkipMs < AGAIN_MS) return
            lastSkipMs = now
            try {
                post(bindUrl("RID" to "${++request}", "CVER" to "1"), mapOf("count" to "1", "ofs" to "${offset++}", "req0__sc" to "skipAd"))
                if (!counted) {
                    counted = true
                    prefs(c).edit().putInt("skipped", skippedCount(c) + 1).apply()
                }
                Log.i(TAG, "ad skipped (${skippedCount(c)} so far)")
            } catch (x: Exception) {
                Log.i(TAG, "skip not sent: ${x.javaClass.simpleName}")
            }
        }

        private fun bindUrl(vararg extra: Pair<String, String>) = "$API/bc/bind?" + form(
            mapOf("name" to "LiquidTV", "loungeIdToken" to token, "SID" to sid, "AID" to "$lastId", "gsessionid" to gsession,
                "device" to "REMOTE_CONTROL", "app" to "web", "VER" to "8", "v" to "2") + extra
        )

        /** A random name for this remote, kept so YouTube sees one remote and not a new one each time. */
        private fun deviceId(): String = prefs(c).getString("remote", null)
            ?: UUID.randomUUID().toString().also { prefs(c).edit().putString("remote", it).apply() }
    }

    // ---------- web ----------

    private fun form(m: Map<String, String>) = m.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }

    private fun send(url: String, body: Map<String, String>?, readMs: Int): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = readMs
        conn.setRequestProperty("Origin", "https://www.youtube.com")
        if (body != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(form(body).toByteArray()) }
        }
        return conn
    }

    private fun post(url: String, body: Map<String, String>): String {
        val conn = send(url, body, 15_000)
        try {
            if (conn.responseCode != 200) throw IOException("answer ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use(Reader::readText)
        } finally {
            conn.disconnect()
        }
    }
}
