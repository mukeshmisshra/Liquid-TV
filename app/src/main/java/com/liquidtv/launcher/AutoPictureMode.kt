package com.liquidtv.launcher

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Auto picture mode: picks the picture mode from what is on screen.
 *
 * Signals: the foreground app (from the accessibility service) and the title of what is playing
 * (from media sessions, via [MediaWatchService]).
 *
 * Decision order:
 *  0. A Live TV channel opened from LiquidTV: by what the channel is. News → Standard picture with the
 *     News sound, sports → Sport, music → Music, films → Movie; other channels go on below.
 *  1. Live sport in the title (cricket, IPL, "IND vs AUS", match, football…) → Sport, in any app.
 *  2. The mode you last picked yourself in this app (per-app memory).
 *  3. Games → Game.  Music apps (YouTube Music, Spotify, JioSaavn…) → Music.
 *     Movie/series apps (Netflix, Prime, Hotstar, SonyLIV, VLC…) → Movie.
 *     YouTube: song / "ft." / official video / lyrical in the title, or a music label's channel → Music;
 *     trailer / movie / episode → Movie.
 *  4. Otherwise your home default (the mode you picked on the launcher; Vivid at first).
 *
 * It only switches when the decision changes (new app or new title), never while the popup is
 * open, and a pick made in the popup is remembered for that app.
 */
object AutoPictureMode {

    private const val PREFS = "auto_picture_mode"
    private const val HOME = "home"

    private val MOVIE_APPS = setOf(
        "com.netflix.ninja", "com.amazon.amazonvideo.livingroom", "in.startv.hotstar", "com.sonyliv",
        "app.netmirror.newtv", "org.videolan.vlc", "com.graymatrix.did", "com.jio.media.ondemand",
        "com.disney.disneyplus", "com.mxtech.videoplayer.television"
    )
    private val YOUTUBE_APPS = setOf("com.google.android.youtube.tv", "org.smarttube.beta", "org.smarttube.stable")
    /** Apps whose films can carry Dolby Atmos (YouTube and Live TV streams never do). */
    private val ATMOS_APPS = setOf(
        "com.netflix.ninja", "com.amazon.amazonvideo.livingroom", "in.startv.hotstar",
        "com.disney.disneyplus", "com.apple.atve.androidtv.appletv"
    )

    fun canSendAtmos(app: String?): Boolean = app in ATMOS_APPS

    private val GAME_APPS = setOf("com.google.android.play.games")
    private val MUSIC_APPS = setOf(
        "com.google.android.youtube.tvmusic", "com.spotify.tv.android", "com.jio.media.jiobeats",
        "com.bsbportal.music", "com.gaana", "com.amazon.mp3", "com.apple.android.music", "com.hungama.myplay.activity"
    )

    /** Not "content": overlays, keyboards, system UI. Ignored for foreground-app tracking. */
    private val IGNORED = setOf(
        "com.android.systemui", "android", "com.google.android.inputmethod.latin",
        "com.google.android.tvrecommendations", "com.google.android.katniss"
    )

    private val SPORT_WORDS = listOf(
        "cricket", "ipl", "match", "t20", "odi", "test match", "world cup", "live score",
        "football", "fifa", "premier league", "kabaddi", "hockey", "tennis", "badminton", "wwe", "ufc",
        "formula 1", "f1", "grand prix", "olympic", "sports", "highlights", "क्रिकेट", "मैच", "मैचों"
    )

    /**
     * Whole words only: "Mismatched" is not a match and "Ripley" has no IPL in it (both used to switch
     * to Sport). "vs"/"v" count only between two names ("IND vs AUS"; "Rocky V" is a film).
     */
    private val SPORT_REGEX = Regex(
        "(?<![\\p{L}\\p{M}\\p{N}])(?:" + SPORT_WORDS.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{M}\\p{N}])" +
            "|\\b[a-z]{2,4} vs?\\.? [a-z]{2,4}\\b"
    )
    /** Music-video titles on YouTube ("Song ft. X", "Official Video", "Lyrical", "Video Song"…). */
    private val MUSIC_WORDS = listOf(
        " ft. ", " ft ", " feat. ", " feat ", "official video", "music video", "official audio", "lyric",
        "video song", "full song", "audio song", " song ", "songs", "remix", "unplugged", "jukebox",
        "mashup", "lofi", "lo-fi", "reprise",
        "official mv", " mv ", "गाना", "गीत"
    )
    /**
     * Channels that put out songs: many of their titles name only the song and the singers ("Daddy Cool
     * (KING Version) | Shah Rukh Khan…" by T-Series), so the title alone sent them to the app's own mode.
     */
    private val MUSIC_CHANNEL_REGEX = Regex(
        "\\b(?:music|songs?|records|\\w*vevo|t-series|saregama|tips official|coke studio|sony music\\w*|zee music\\w*)\\b| - topic\\b"
    )
    /** The same labels also show these, which are not songs. */
    private val NOT_A_SONG = listOf(
        "trailer", "teaser", "full movie", "web series", "episode", "scene", "interview", "podcast", "making of"
    )

    private val MOVIE_WORDS = listOf(
        "trailer", "teaser", "movie", "film", "episode", "season", "full movie", "web series",
        "scene", "imax", "dolby", "fight", "clips", "4k", "hdr"
    )

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var foregroundPkg: String? = null
    private var mediaPkg: String? = null
    private var mediaTitle: String? = null
    /** Who the video is by (YouTube: the channel). */
    private var mediaChannel: String? = null
    private var lastDecisionKey: String? = null
    var popupOpen = false

    /** What a Live TV channel shows, as far as picture and sound care. */
    enum class LiveKind(val pickKey: String, val mode: Int, val label: String) {
        NEWS("pick_live_news", PictureTuning.STANDARD, "news channels"),
        SPORT("pick_sport", PictureTuning.SPORT, "sport"),
        MUSIC("pick_music", PictureTuning.MUSIC, "songs"),
        MOVIE("pick_live_movie", PictureTuning.MOVIE, "film channels")
    }

    /** From the playlist's group ("News;Business"); null when the channel fits none of them. */
    fun liveKind(group: String): LiveKind? {
        val g = group.lowercase()
        return when {
            "sports" in g -> LiveKind.SPORT
            "news" in g || "business" in g -> LiveKind.NEWS
            "music" in g -> LiveKind.MUSIC
            "movies" in g -> LiveKind.MOVIE
            else -> null
        }
    }

    private var live: LiveKind? = null
    /** The player that opened for [live]; other apps opened over it are judged as themselves. */
    private var livePlayer: String? = null

    /** LiquidTV is about to open a Live TV channel in a player (null: it didn't open after all). */
    fun onLiveChannel(kind: LiveKind?) {
        live = kind
        livePlayer = null
        foregroundPkg = HOME
    }

    private fun liveKindIn(app: String): LiveKind? = live.takeIf { app == livePlayer }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", true)

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("enabled", on).apply()
        lastDecisionKey = null
        if (on) schedule(c) else PictureTuning.setNews(c, false)
    }

    fun onForegroundApp(c: Context, pkg: String?, className: String?) {
        if (pkg.isNullOrBlank() || pkg in IGNORED) return
        val key = if (pkg == c.packageName) {
            // Only the launcher's own home screen counts; our overlays/dialogs are ignored.
            if (className?.contains("MainActivity") == true) HOME else return
        } else pkg
        if (key == foregroundPkg) return
        foregroundPkg = key
        if (key == HOME) live = null
        else if (live != null && livePlayer == null) livePlayer = key
        schedule(c)
    }

    /** The app on screen, and the app whose media title is in use (MediaWatchService breaks ties with them). */
    val screenApp: String? get() = foregroundPkg
    val titleApp: String? get() = mediaPkg

    /**
     * [active]: playing, or only paused/buffering. The title is kept while paused, so pausing a match
     * no longer switches Sport to the app's own mode (and back on resume).
     */
    fun onMedia(c: Context, pkg: String?, title: String?, channel: String?, active: Boolean) {
        val t = if (active) title else null
        val by = if (active) channel else null
        if (pkg == mediaPkg && t == mediaTitle && by == mediaChannel) return
        mediaPkg = pkg
        mediaTitle = t
        mediaChannel = by
        schedule(c)
    }

    private var lastSignal: Int? = null

    /**
     * The picture mode changed. When a video of another kind starts (ordinary, HDR10, HLG), the TV goes to
     * the mode last used for that kind, whatever was decided for this video a moment before: decide again.
     */
    fun onPictureMode(c: Context, mode: Int) {
        val signal = PictureTuning.signalOf(mode)
        val before = lastSignal
        lastSignal = signal
        if (before == null || before == signal || !isEnabled(c)) return
        lastDecisionKey = null
        schedule(c)
    }

    private fun currentTitle(app: String) =
        if (mediaPkg == app) mediaTitle?.lowercase()?.let { " $it " } else null

    private fun currentChannel(app: String) = if (mediaPkg == app) mediaChannel else null

    private fun isSport(title: String?) = title != null && SPORT_REGEX.containsMatchIn(title)

    /**
     * A song playing in YouTube (title words, or a music label's channel), like sport this beats the app's
     * remembered pick. [title] in lower case with a space at both ends.
     */
    fun isMusicVideo(app: String, title: String?, channel: String?): Boolean {
        if (app !in YOUTUBE_APPS || title == null) return false
        if (MUSIC_WORDS.any { title.contains(it) }) return true
        return channel != null && MUSIC_CHANNEL_REGEX.containsMatchIn(channel.lowercase()) && NOT_A_SONG.none { title.contains(it) }
    }

    /**
     * Remember a mode the user picked in the popup. Picked while sport is playing → used for all
     * sport from now on; otherwise → for the app on screen (or as the home default).
     * The pick is also marked as the current decision, so auto never flips it back right away.
     */
    fun rememberUserPick(c: Context, mode: Int): String {
        val app = foregroundPkg ?: HOME
        val title = currentTitle(app)
        val kind = liveKindIn(app)
        val sport = kind == null && app != HOME && isSport(title)
        val music = kind == null && !sport && app != HOME && isMusicVideo(app, title, currentChannel(app))
        prefs(c).edit().putInt(
            when { kind != null -> kind.pickKey; sport -> "pick_sport"; music -> "pick_music"; else -> "pick_$app" }, mode
        ).apply()
        lastDecisionKey = "$app|$title|$kind|$mode"
        return when {
            kind != null -> kind.label
            sport -> "sport"
            music -> "songs"
            app == HOME -> "home"
            else -> appLabel(c, app)
        }
    }

    /** Forget the remembered pick for one app (test hook / reset). */
    fun forgetPick(c: Context, app: String) {
        prefs(c).edit().remove("pick_$app").apply()
        lastDecisionKey = null
    }

    fun appLabel(c: Context, pkg: String): String = try {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    private fun schedule(c: Context) {
        val app = c.applicationContext
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ evaluate(app) }, 1800L)
    }

    private fun evaluate(c: Context) {
        if (!isEnabled(c)) return
        if (popupOpen) {
            schedule(c)
            return
        }
        val app = foregroundPkg ?: return
        // The title only counts when it belongs to the app on screen.
        val title = currentTitle(app)
        val kind = liveKindIn(app)
        PictureTuning.setNews(c, kind == LiveKind.NEWS)
        val decision = decide(c, app, title, kind)
        val key = "$app|$title|$kind|$decision"
        if (key == lastDecisionKey) return
        lastDecisionKey = key
        val current = PictureTuning.currentMode(c)
        val target = PictureTuning.hardwareModeForCurrent(current, decision)
        if (target == current || PictureTuning.baseMode(current) == decision) return
        try {
            Settings.Global.putInt(c.contentResolver, "picture_mode", target)
            // RemoteButtonService's picture_mode observer applies the tuning for the new mode.
        } catch (_: Exception) {
        }
    }

    fun isMovieTitle(app: String, title: String?): Boolean =
        app in YOUTUBE_APPS && title != null && MOVIE_WORDS.any { title.contains(it) }

    fun decide(c: Context, app: String, title: String?, live: LiveKind? = null): Int {
        val p = prefs(c)
        if (live != null) return p.getInt(live.pickKey, live.mode)
        if (isSport(title)) return p.getInt("pick_sport", PictureTuning.SPORT)
        if (isMusicVideo(app, title, currentChannel(app))) return p.getInt("pick_music", PictureTuning.MUSIC)
        if (isMovieTitle(app, title)) return PictureTuning.MOVIE
        if (p.contains("pick_$app")) return p.getInt("pick_$app", PictureTuning.STANDARD)
        if (app in GAME_APPS || isGame(c, app)) return PictureTuning.GAME
        if (app in MUSIC_APPS) return PictureTuning.MUSIC
        if (app in MOVIE_APPS) return PictureTuning.MOVIE
        return homeDefault(c)
    }

    private fun homeDefault(c: Context): Int {
        val p = prefs(c)
        if (!p.contains("pick_$HOME")) {
            // First run: keep whatever the user had (Vivid on this TV) as the everyday default.
            val cur = PictureTuning.baseMode(PictureTuning.currentMode(c))
            p.edit().putInt("pick_$HOME", if (PictureTuning.isManaged(cur)) cur else PictureTuning.STANDARD).apply()
        }
        return p.getInt("pick_$HOME", PictureTuning.STANDARD)
    }

    private fun isGame(c: Context, pkg: String): Boolean = try {
        val ai = c.packageManager.getApplicationInfo(pkg, 0)
        ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    } catch (_: Exception) {
        false
    }
}
