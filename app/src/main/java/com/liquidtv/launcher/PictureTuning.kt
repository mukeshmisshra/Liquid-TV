package com.liquidtv.launcher

import android.content.Context
import android.provider.Settings
import java.util.Calendar

/**
 * Expert picture tuning for this TV's (MediaTek) picture modes.
 *
 * Most picture values are stored by the TV per mode, so they are written once into each mode.
 * AI super-resolution and low-blue-light are ONE TV-wide value, so they must be set again on
 * every mode change. [applyFor] is called whenever picture_mode changes (popup, TV menu, anything)
 * and also re-asserts the tuning if the TV menu reset it.
 *
 * Night (22:00–06:00): backlight 75 (Energy Saving keeps 60), warm colour temperature (except
 * Game), low blue light "Low" and less bass; daytime restores each mode's normal values. From 19:00
 * the backlight comes down to the night level in small steps instead of all at once at 22:00.
 *
 * Per mode the user can pick "Original" (the TV's values read on 2026-12-11, see
 * picture_mode_baseline.txt) instead of the expert tuning.
 */
object PictureTuning {

    const val MOVIE = 9
    const val SPORT = 2
    const val VIVID = 3
    const val STANDARD = 7
    const val GAME = 10
    const val ENERGY = 11
    /**
     * Music = the TV's "User" slot (picture_mode 0). The TV has no free hardware mode, so LiquidTV
     * turns User into a tuned Music mode. User's own values (TV menu, tvpicture recipes) are saved
     * before the tuning overwrites them; "Tuning: Original" gives them back and leaves User alone.
     */
    const val MUSIC = 0

    // Hardware slots, seven to each kind of HDR signal, always in this order:
    // [0]=User/Music, [1]=Standard, [2]=Vivid, [3]=Sport, [4]=Movie, [5]=Game, [6]=Energy Saving
    private val SLOT_ORDER = listOf(MUSIC, STANDARD, VIVID, SPORT, MOVIE, GAME, ENERGY)

    /**
     * First slot of each kind: HDR10 (14), HDR10+ (21) and HLG (28) as in TvSettingsPlus, and 54, where this
     * TV puts HLG video with ordinary colours (many "HDR" songs on YouTube; seen on 2026-12-22). The TV
     * refuses a slot of another kind, so an unknown kind means modes, tuning and sound do nothing.
     */
    private val HDR_STARTS = listOf(14, 21, 28, 54)
    private val DOVI_MODES = setOf(5, 6, 13) // 5=DV Bright, 6=DV Dark, 13=DV Vivid

    private fun hdrStart(mode: Int): Int? = HDR_STARTS.firstOrNull { mode in it until it + SLOT_ORDER.size }

    fun isHdrMode(mode: Int): Boolean = hdrStart(mode) != null
    fun isDolbyVisionMode(mode: Int): Boolean = mode in DOVI_MODES

    /** The kind of picture signal [mode] belongs to: 0 for ordinary video, else a number of its own. */
    fun signalOf(mode: Int): Int = if (isDolbyVisionMode(mode)) 5 else hdrStart(mode) ?: 0

    /** Maps any SDR or HDR hardware slot to its canonical base mode (MOVIE, MUSIC, ...). */
    fun baseMode(mode: Int): Int = hdrStart(mode)?.let { SLOT_ORDER[mode - it] } ?: when (mode) {
        6 -> MOVIE
        13 -> VIVID
        5 -> STANDARD
        else -> mode
    }

    /** Resolves [logicalMode] (SDR constant) to the matching hardware slot for the TV's current signal (SDR vs HDR/HLG/DV). */
    fun hardwareModeFor(c: Context, logicalMode: Int): Int = hardwareModeForCurrent(currentMode(c), logicalMode)

    fun hardwareModeForCurrent(cur: Int, logicalMode: Int): Int {
        val base = baseMode(logicalMode)
        val idx = SLOT_ORDER.indexOf(base)
        if (idx < 0) return base
        hdrStart(cur)?.let { return it + idx }
        return if (isDolbyVisionMode(cur)) when (base) {
            MOVIE, ENERGY -> 6
            VIVID, SPORT -> 13
            else -> 5
        } else base
    }

    private const val K_BACKLIGHT = "picture_backlight"
    private const val K_CONTRAST = "picture_contrast"
    private const val K_SATURATION = "picture_saturation"
    private const val K_SHARPNESS = "picture_sharpness"
    private const val K_TEMP = "picture_color_temperature" // 1 Cool, 2 Standard, 3 Warm
    private const val K_GAMMA = "picture_gamma"            // 1 Dark, 2 Middle, 3 Bright
    private const val K_MJC = "tv_picture_advance_video_mjc_effect"
    private const val K_LOCAL_CONTRAST = "tv_picture_video_local_contrast_control"
    private const val K_BLUE_STRETCH = "tv_picture_video_blue_stretch"
    private const val K_GAME = "tv_picture_video_game_mode"
    private const val K_DNR = "tv_picture_advance_video_dnr"               // 0 Off .. 3 High
    private const val K_MPEG_NR = "tv_picture_advance_video_mpeg_nr"       // 0 Off .. 3 High (block noise)
    private const val K_ADAPTIVE_LUMA = "tv_picture_video_adaptive_luma_control" // 0 Off .. 3 High
    private const val K_FLESH_TONE = "tv_picture_video_flesh_tone"             // TV-wide: 0 Off, 1 Low .. 4
    private const val K_DE_CONTOUR = "tv_picture_video_de_counter"             // TV-wide: 0 Off, 1 Low .. 4
    private const val K_AISR = "tv_picture_video_aisr"             // TV-wide
    private const val K_LOW_BLUE = "tv_picture_video_low_bluelight" // TV-wide, 0 Off .. 3 High

    // Sound is TV-wide too; the TV's settings service applies these keys live (g_audio__dolby_*).
    private const val K_SOUND_MODE = "sound_advanced_sound_mode"   // Dolby: 2 Movie 3 Music 4 Game 5 News 8 Standard 9 Stadium 10 User
    private const val K_ATMOS = "sound_advanced_dolby_atmos"        // 0 Off, 1 On
    private const val K_DIALOG = "sound_advanced_dialogue_enhancer" // 0 Off, 1 Low, 2 Medium, 3 High
    private const val K_VIRTUALIZER = "sound_advanced_surround_virtualizer" // 0 Off, 1 On, 2 Auto
    private const val K_LEVELER = "sound_advanced_volume_leveler"   // 0 Off, 1 On
    private const val K_BASS = "sound_bass"                         // 0..100, 50 flat (g_audio__aud_bass)

    // The TV's own 5-band equalizer (g_fusion_sound__equalizer_*). The TV gives no range for it, so the
    // tuning stays inside the values the TV itself had (0..30): a higher number lifts that band.
    private val EQ_KEYS = listOf("120hz", "500hz", "1500hz", "5000hz", "10000hz").map { "sound_equalizer_detail_$it" }
    private const val K_SOUND_STYLE = "sound_style" // 0 = User: only then are the equalizer bands the TV's to follow

    /** Not a picture mode: the sound of a news channel, played with the Standard picture. */
    const val NEWS_SOUND = 100

    /**
     * Sound that suits each picture mode, so picking a picture mode also gives its best sound:
     * Movie = full dynamics (no leveler) with clear dialogue; Sport = stadium feel, commentary
     * lifted; Game = Dolby game mode, nothing that delays or flattens effects; Energy = news-style
     * voice focus; Standard = balanced everyday sound. Dolby Atmos stays on everywhere.
     * [eq]: 120 Hz, 500 Hz, 1.5 kHz (voices), 5 kHz (clarity), 10 kHz (air).
     */
    private fun sound(
        mode: Int, dolbyMode: Int, dialog: Int, virtualizer: Int, leveler: Int, bass: Int, eq: List<Int>, atmos: Int = 1
    ) = mode to linkedMapOf(
        K_SOUND_MODE to dolbyMode, K_ATMOS to atmos, K_DIALOG to dialog,
        K_VIRTUALIZER to virtualizer, K_LEVELER to leveler, K_BASS to bass
    ).apply { EQ_KEYS.zip(eq).forEach { (k, v) -> put(k, v) } }

    private val MOVIE_EQ = listOf(10, 0, 8, 15, 12)
    private val SOUND: Map<Int, Map<String, Int>> = mapOf(
        sound(MOVIE, 2, 1, 1, 0, bass = 55, eq = MOVIE_EQ),
        sound(STANDARD, 8, 1, 1, 1, bass = 50, eq = listOf(0, 0, 8, 15, 10)),
        sound(VIVID, 2, 1, 1, 0, bass = 55, eq = MOVIE_EQ),      // Vivid sounds like Movie (user's choice)
        sound(SPORT, 9, 2, 1, 1, bass = 52, eq = listOf(5, 0, 18, 20, 8)),
        sound(GAME, 4, 0, 1, 0, bass = 55, eq = listOf(10, 0, 5, 20, 15)),
        sound(ENERGY, 5, 2, 0, 1, bass = 48, eq = listOf(0, 0, 20, 18, 5)),
        // Music: Dolby Music, wide stage, full dynamics, no dialogue lift, extra bass.
        sound(MUSIC, 3, 0, 1, 0, bass = 65, eq = listOf(15, 0, 0, 15, 15)),
        sound(NEWS_SOUND, 5, 2, 0, 1, bass = 48, eq = listOf(0, 0, 20, 18, 5))
    )

    /** The TV's sound as read on 2026-12-12, before LiquidTV first set it ("Tuning: Original"). */
    private val ORIGINAL_SOUND = sound(0, 2, 1, 1, 1, bass = 50, eq = listOf(0, 0, 0, 30, 25), atmos = 0).second

    /** The TV-wide sound a picture mode plays with: Standard gives way to the News sound on a news channel. */
    fun soundProfile(baseMode: Int, news: Boolean): Int = if (news && baseMode == STANDARD) NEWS_SOUND else baseMode

    /** The tuned sound values of a mode or of [NEWS_SOUND]. */
    fun soundOf(profile: Int): Map<String, Int> = SOUND[profile].orEmpty()

    /** True while a news channel is on ([AutoPictureMode] sets it). */
    @Volatile var newsOn = false
        private set

    fun setNews(c: Context, on: Boolean) {
        if (newsOn == on) return
        newsOn = on
        currentMode(c).let { if (it >= 0) applyFor(c, it) }
    }

    private fun profile(
        backlight: Int, contrast: Int, saturation: Int, sharpness: Int, temp: Int, gamma: Int,
        mjc: Int, localContrast: Int, blueStretch: Int, game: Int,
        dnr: Int, mpegNr: Int, adaptiveLuma: Int
    ) = linkedMapOf(
        K_BACKLIGHT to backlight, K_CONTRAST to contrast, K_SATURATION to saturation,
        K_SHARPNESS to sharpness, K_TEMP to temp, K_GAMMA to gamma, K_MJC to mjc,
        K_LOCAL_CONTRAST to localContrast, K_BLUE_STRETCH to blueStretch, K_GAME to game,
        K_DNR to dnr, K_MPEG_NR to mpegNr, K_ADAPTIVE_LUMA to adaptiveLuma
    )

    /*
     * Pro tuning (2026-12-12), the way a calibrator sets up modes without a meter:
     * - Movie = filmmaker style: warm white, dark gamma for dim rooms, no sharpening, no dynamic
     *   brightness tricks. Motion smoothing only Low: the panel runs at 60 Hz only (no frame-rate
     *   matching), so 24p film judders without a little smoothing; Low avoids the "soap opera" look.
     * - Standard = accurate everyday picture: neutral white, light sharpening, low processing.
     * - Vivid = bright room: cool white and extra punch, but sharpening kept low to avoid halos.
     * - Sport = neutral white (true grass/jersey colours), medium motion smoothing for fast play.
     * - Game = lowest latency: game mode on, all motion and noise processing off.
     * - Energy Saving = backlight 60, warm and calm.
     * Noise reduction stays low (1) on streaming modes: it hides blockiness from compressed video
     * without smearing detail. Contrast/saturation 50 are the panel's neutral points.
     */
    private val TUNED: Map<Int, Map<String, Int>> = mapOf(
        //                bl  con sat shp tmp gam mjc lc  bs gm dnr mpg luma
        MOVIE to profile(100, 50, 50, 0, 3, 1, 1, 1, 0, 0, 0, 1, 0),
        SPORT to profile(100, 58, 55, 5, 2, 2, 2, 2, 0, 0, 1, 1, 2),
        VIVID to profile(100, 62, 54, 4, 1, 2, 2, 2, 0, 0, 1, 1, 2),
        STANDARD to profile(100, 50, 50, 3, 2, 2, 1, 2, 0, 0, 1, 1, 1),
        GAME to profile(100, 50, 55, 3, 2, 2, 0, 1, 0, 1, 0, 0, 1),
        ENERGY to profile(60, 50, 50, 3, 3, 2, 1, 1, 0, 0, 1, 1, 1),
        // Music videos: neutral white, richer stage lighting without clipping faces, clean smoothness.
        MUSIC to profile(100, 55, 56, 3, 2, 2, 1, 2, 0, 0, 1, 1, 1)
    )

    /*
     * Eye calibration with test patterns on 2026-12-12 (black-level bars, near-white bars):
     * - Brightness 43: the darkest bar (level 2 of 255) only just visible; at 50 blacks looked grey.
     * - Contrast 55 still shows every near-white bar (no clipping) and adds punch.
     * - White balance: near-white looked yellow at the Standard colour temperature; red/green
     *   gain down a little and blue up removed it. Applied to the modes that use that temperature.
     */
    private const val K_BRIGHTNESS = "picture_brightness"
    private const val K_GAIN_R = "tv_picture_color_tune_gain_red"
    private const val K_GAIN_G = "tv_picture_color_tune_gain_green"
    private const val K_GAIN_B = "tv_picture_color_tune_gain_blue"
    private val NEUTRAL_WB = mapOf(K_GAIN_R to 47, K_GAIN_G to 48, K_GAIN_B to 53)
    private val VIVID_SKIN_WB = mapOf(K_GAIN_R to 49, K_GAIN_G to 49, K_GAIN_B to 51)
    private val FACTORY_CAL = mapOf(K_BRIGHTNESS to 50, K_GAIN_R to 50, K_GAIN_G to 50, K_GAIN_B to 50)
    private val CALIBRATED: Map<Int, Map<String, Int>> = mapOf(
        // Movie: daytime backlight 90 / brightness 44 / contrast 52 keeps shadows visible in daylight
        // while keeping warm film balance; Night rule still dims backlight cleanly to 75 at 22:00+.
        MOVIE to mapOf(K_BACKLIGHT to 90, K_BRIGHTNESS to 44, K_CONTRAST to 52,
            K_GAIN_R to 48, K_GAIN_G to 49, K_GAIN_B to 52),
        STANDARD to mapOf(K_BRIGHTNESS to 43, K_CONTRAST to 55) + NEUTRAL_WB,
        VIVID to mapOf(K_BRIGHTNESS to 43) + VIVID_SKIN_WB,
        SPORT to mapOf(K_BRIGHTNESS to 43) + NEUTRAL_WB,
        GAME to mapOf(K_BRIGHTNESS to 43, K_CONTRAST to 55) + NEUTRAL_WB,
        ENERGY to mapOf(K_BRIGHTNESS to 43),
        MUSIC to mapOf(K_BRIGHTNESS to 43) + NEUTRAL_WB
    )

    private val ORIGINAL: Map<Int, Map<String, Int>> = mapOf(
        MOVIE to profile(100, 50, 50, 0, 3, 2, 0, 0, 0, 0, 0, 0, 0),
        SPORT to profile(100, 60, 60, 14, 2, 2, 2, 2, 0, 0, 2, 2, 2),
        VIVID to profile(100, 80, 55, 12, 2, 2, 2, 3, 1, 0, 2, 2, 3),
        STANDARD to profile(100, 50, 50, 10, 2, 2, 2, 2, 0, 0, 2, 2, 2),
        GAME to profile(100, 40, 60, 5, 2, 2, 2, 1, 0, 0, 0, 0, 1),
        ENERGY to profile(60, 50, 50, 12, 2, 2, 2, 2, 0, 0, 2, 2, 2)
    )

    private fun aisrFor(mode: Int, original: Boolean) = when {
        original -> 3
        mode == GAME -> 0
        else -> 2
    }

    private const val NIGHT_BACKLIGHT = 75
    private const val NIGHT_HDR_BACKLIGHT = 85

    /** Test hook only (adb broadcast): null = follow the clock. */
    @Volatile var forceNight: Boolean? = null

    fun isNight(now: Calendar = Calendar.getInstance()): Boolean {
        forceNight?.let { return it }
        val h = now.get(Calendar.HOUR_OF_DAY)
        return h >= 22 || h < 6
    }

    private const val EVENING_START_MIN = 19 * 60
    private const val EVENING_STEP_MIN = 15
    const val EVENING_STEPS = 12 // 19:00 to 22:00, a quarter of an hour each

    /** 1..[EVENING_STEPS] between 19:00 and 22:00, else 0. */
    fun eveningStep(now: Calendar = Calendar.getInstance()): Int {
        if (forceNight != null) return 0
        val min = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return if (min in EVENING_START_MIN until EVENING_START_MIN + EVENING_STEPS * EVENING_STEP_MIN)
            (min - EVENING_START_MIN) / EVENING_STEP_MIN + 1 else 0
    }

    /** Changes whenever the time of day asks for other values: day 0, evening 1..12, night 100. */
    fun timePhase(): Int = if (isNight()) 100 else eveningStep()

    /** Backlight [v] at this time of day. [ownerSet]: the owner chose it, so only the night rule lowers it. */
    fun dimmed(v: Int, night: Boolean, evening: Int, hdr: Boolean, ownerSet: Boolean): Int {
        val low = if (hdr) NIGHT_HDR_BACKLIGHT else NIGHT_BACKLIGHT
        return when {
            night -> minOf(v, low)
            evening > 0 && !ownerSet -> minOf(v, 100 - (100 - low) * evening / EVENING_STEPS)
            else -> v
        }
    }

    private const val NIGHT_BASS_CUT = 10
    private const val NIGHT_BASS_FLOOR = 45

    /** Bass goes through walls: less of it at night, never thinner than [NIGHT_BASS_FLOOR] unless it already was. */
    fun nightBass(v: Int): Int = if (v <= NIGHT_BASS_FLOOR) v else maxOf(NIGHT_BASS_FLOOR, v - NIGHT_BASS_CUT)

    /** The daytime bass that gives [v] at night, so bass the owner picks at night is what they keep hearing. */
    fun dayBass(v: Int): Int = if (v <= NIGHT_BASS_FLOOR) v else minOf(100, v + NIGHT_BASS_CUT)

    /** The owner's Motion choice from the Status sheet; null = each mode's own tuning. */
    enum class Motion { CINEMA, SMOOTH }

    private const val K_MOTION = "motion_choice"

    fun motionChoice(c: Context): Motion? =
        prefs(c).getString(K_MOTION, null)?.let { v -> Motion.values().firstOrNull { it.name == v } }

    /** Motion level for a mode tuned to [tuned]: Cinema turns smoothing off, Smooth never leaves it off. Game stays off (lag). */
    fun motionValue(choice: Motion?, tuned: Int, game: Boolean): Int = when {
        game || choice == null -> tuned
        choice == Motion.CINEMA -> 0
        else -> maxOf(tuned, 1)
    }

    /**
     * Sets motion smoothing only (it used to change sharpness, noise reduction and sound as well),
     * and remembers it, so neither a picture-mode change nor Friday's drift check undoes it.
     */
    fun setMotion(c: Context, choice: Motion) {
        prefs(c).edit().putString(K_MOTION, choice.name).apply()
        val mode = currentMode(c)
        val value = expected(c, mode)[K_MJC] ?: motionValue(choice, 1, game = false)
        Settings.Global.putInt(c.contentResolver, K_MJC, value)
        lastApplyMs = System.currentTimeMillis()
    }

    /** True when motion smoothing is off right now. */
    fun isMotionOff(c: Context): Boolean = try {
        Settings.Global.getInt(c.contentResolver, K_MJC, 1) == 0
    } catch (_: Exception) {
        false
    }

    fun isManaged(mode: Int): Boolean = TUNED.containsKey(baseMode(mode)) || isDolbyVisionMode(mode)

    private fun prefs(c: Context) = c.getSharedPreferences("picture_tuning", Context.MODE_PRIVATE)

    fun usesOriginal(c: Context, mode: Int) = prefs(c).getBoolean("orig_${baseMode(mode)}", false)

    /**
     * [restoreUserValues]: for Music, switching to Original also puts back the User values saved before
     * the Music tuning overwrote them (on the next [applyFor]). tvpicture passes false: it writes its
     * own recipe right after.
     */
    fun setUsesOriginal(c: Context, mode: Int, original: Boolean, restoreUserValues: Boolean = true) {
        val base = baseMode(mode)
        val e = prefs(c).edit().putBoolean("orig_$base", original)
        if (base == MUSIC) e.putBoolean(K_USER_RESTORE_PENDING, original && restoreUserValues)
        e.apply()
    }

    private const val K_USER_BACKUP = "user_mode_backup"
    private const val K_USER_RESTORE_PENDING = "user_mode_restore_pending"

    /** Per-mode picture keys the Music tuning writes into the User slot (TV-wide keys excluded). */
    private val MUSIC_PICTURE_KEYS: Set<String> get() = TUNED[MUSIC].orEmpty().keys + CALIBRATED[MUSIC].orEmpty().keys

    /**
     * Before the Music tuning overwrites User values that are not LiquidTV's own (day or night), save
     * them: they were the user's settings, and were lost without a copy.
     */
    private fun backupUserValues(c: Context) {
        val cr = c.contentResolver
        val live = MUSIC_PICTURE_KEYS.mapNotNull { k ->
            val v = try { Settings.Global.getInt(cr, k, Int.MIN_VALUE) } catch (_: Exception) { Int.MIN_VALUE }
            if (v == Int.MIN_VALUE) null else k to v
        }.toMap()
        val ours = ownValues(c, MUSIC)
        if (live.none { (k, v) -> ours.none { it[k] == v } }) return
        prefs(c).edit().putString(K_USER_BACKUP, org.json.JSONObject(live as Map<*, *>).toString()).apply()
        android.util.Log.i("LiquidTV_Picture", "Saved User mode values before the Music tuning: $live")
    }

    /** Once, after Music was switched to Original: put the saved User values back. */
    private fun restoreUserValues(c: Context) {
        val p = prefs(c)
        if (!p.getBoolean(K_USER_RESTORE_PENDING, false)) return
        p.edit().putBoolean(K_USER_RESTORE_PENDING, false).apply()
        val cr = c.contentResolver
        val saved = p.getString(K_USER_BACKUP, null)
        if (saved == null) {
            // Nothing of the owner's to give back: at least don't leave the night's dim, warm picture behind.
            try {
                val day = TUNED.getValue(MUSIC)
                for (k in listOf(K_BACKLIGHT, K_TEMP)) Settings.Global.putInt(cr, k, day.getValue(k))
            } catch (_: Exception) {
            }
            return
        }
        try {
            val o = org.json.JSONObject(saved)
            for (k in MUSIC_PICTURE_KEYS) {
                if (!o.has(k)) continue
                val v = o.getInt(k)
                if (Settings.Global.getInt(cr, k, Int.MIN_VALUE) != v) Settings.Global.putInt(cr, k, v)
            }
        } catch (_: Exception) {
        }
    }

    fun currentMode(c: Context): Int = try {
        Settings.Global.getInt(c.contentResolver, "picture_mode", -1)
    } catch (_: Exception) {
        -1
    }

    /** When [applyFor] last wrote a value. */
    @Volatile var lastApplyMs = 0L

    /** The owner used the TV's settings screens after our last write: a drift since then is theirs. */
    fun ownerChanged(lastSettingsKeyMs: Long, lastApplyMs: Long, lastCleanScanMs: Long): Boolean =
        lastSettingsKeyMs > maxOf(lastApplyMs, lastCleanScanMs)

    /** When a scan last found no drift, or last adopted the owner's values: a settings visit before it is used up. */
    @Volatile var lastCleanScanMs = 0L

    /** What was last written into (or found right in) each picture mode: those values are not the owner's doing. */
    private val lastWritten = java.util.concurrent.ConcurrentHashMap<Int, Map<String, Int>>()

    /** Whether [lastWritten] of a mode are night values: bass the owner chose on top of them is a night choice. */
    private val writtenAtNight = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /**
     * Keeps what the owner has just changed in the TV's settings, before anything of ours is written
     * again. Only Friday's scan did this, so a change made shortly before the evening's next step, or
     * before an app with another picture mode was opened, was written over and lost.
     */
    fun keepOwnerChanges(c: Context, mode: Int): List<String> {
        val settled = System.currentTimeMillis() - lastModeChangeMs > 6_000L
        if (!isManaged(mode) || !settled || AutoPictureMode.popupOpen) return emptyList()
        if (!ownerChanged(RemoteButtonService.lastSettingsKeyMs, lastApplyMs, lastCleanScanMs)) return emptyList()
        return adoptOwnerValues(c, mode)
    }

    /** Every set of values LiquidTV itself puts into [mode] over a day. */
    private fun ownValues(c: Context, mode: Int): List<Map<String, Int>> =
        listOfNotNull(lastWritten[mode], expected(c, mode, night = true)) +
            (0..EVENING_STEPS).map { expected(c, mode, night = false, evening = it) }

    /**
     * Live values the owner may have set: not one of [ours]. Without this, the night's backlight 75 and
     * warm colour still on screen in the morning were taken for the owner's choice and kept all day.
     */
    fun notOurs(live: Map<String, Int>, ours: List<Map<String, Int>>): Map<String, Int> =
        live.filter { (k, v) -> ours.none { it[k] == v } }

    /** Live values that differ from [want] and are not already kept for the owner. */
    fun newOwnerValues(live: Map<String, Int>, want: Map<String, Int>, stored: Map<String, Int>): Map<String, Int> =
        live.filter { (k, v) -> want[k] != null && want[k] != v && stored[k] != v }

    /** [base] with the owner's values for keys it already has (owner values for other keys are ignored). */
    fun merge(base: Map<String, Int>, overrides: Map<String, Int>): Map<String, Int> =
        base.mapValues { (k, v) -> overrides[k] ?: v }

    private const val OWNER_PREFS = "picture_owner_overrides"

    private fun ownerOverrides(c: Context, mode: Int): Map<String, Int> = try {
        val o = org.json.JSONObject(c.getSharedPreferences(OWNER_PREFS, Context.MODE_PRIVATE).getString("m$mode", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getInt(it) }
    } catch (_: Exception) {
        emptyMap()
    }

    private fun saveOwnerOverrides(c: Context, key: Int, values: Map<String, Int>) =
        c.getSharedPreferences(OWNER_PREFS, Context.MODE_PRIVATE).edit()
            .putString("m$key", org.json.JSONObject(values as Map<*, *>).toString()).apply()

    /** Owner values without the ones an earlier version took over from the night rules by mistake. */
    fun withoutNightLeftovers(stored: Map<String, Int>): Map<String, Int> {
        if (stored[K_BACKLIGHT] != NIGHT_BACKLIGHT) return stored
        return stored.filterNot { (k, v) ->
            k == K_BACKLIGHT || (k == K_TEMP && v == 3) || (k == K_LEVELER && v == 1) || (k == K_DIALOG && v == 2)
        }
    }

    private const val K_LEFTOVERS_FIXED = "night_leftovers_fixed"

    /** Once: undo the night values that were kept as the owner's own (Music stayed at 75 and warm in the day). */
    private fun fixNightLeftovers(c: Context) {
        val p = prefs(c)
        if (p.getBoolean(K_LEFTOVERS_FIXED, false)) return
        p.edit().putBoolean(K_LEFTOVERS_FIXED, true).apply()
        for (m in SLOT_ORDER) {
            val stored = ownerOverrides(c, m)
            val fixed = withoutNightLeftovers(stored)
            if (fixed.size != stored.size) {
                saveOwnerOverrides(c, m, fixed)
                android.util.Log.i("LiquidTV_Picture", "Mode $m: night values no longer kept as the owner's: ${stored - fixed.keys}")
            }
        }
        if (usesOriginal(c, MUSIC) && !p.contains(K_USER_BACKUP)) p.edit().putBoolean(K_USER_RESTORE_PENDING, true).apply()
    }

    /**
     * The owner changed picture/sound values of [mode] themselves: keep them for good (day and
     * night; the night comfort rules still apply on top). Returns "key old->new" lines.
     */
    fun adoptOwnerValues(c: Context, mode: Int): List<String> {
        if (currentMode(c) != mode) return emptyList()
        val baseKey = baseMode(mode)
        val cr = c.contentResolver
        val want = expected(c, mode, night = false, evening = 0)
        val night = writtenAtNight[mode] ?: isNight()
        val soundKey = soundProfile(baseKey, newsOn)
        val lines = mutableListOf<String>()
        val tunable = (TUNED[baseKey].orEmpty().keys + CALIBRATED[baseKey].orEmpty().keys + FACTORY_CAL.keys +
            ORIGINAL[baseKey].orEmpty().keys + SOUND[soundKey].orEmpty().keys)
        val expectedNow = expected(c, mode).filterKeys { it in tunable }
        val live = expectedNow.keys.associateWith { k ->
            try { Settings.Global.getInt(cr, k, Int.MIN_VALUE) } catch (_: Exception) { Int.MIN_VALUE }
        }.filterValues { it != Int.MIN_VALUE }
        // What we wrote ourselves last is not the owner's; right after a start that isn't known, so then
        // nothing that LiquidTV would write at some time of day counts.
        val theirs = notOurs(live, lastWritten[mode]?.let { listOf(it) } ?: ownValues(c, mode))
        // A news channel's sound is kept apart from Standard's.
        for ((key, part) in theirs.entries.groupBy({ if (it.key.startsWith("sound_")) soundKey else baseKey }, { it.toPair() })) {
            val stored = ownerOverrides(c, key)
            val current = stored.toMutableMap()
            // At night a capped key (e.g. backlight) differs because of the night rule: the owner's
            // value is still the one to keep. Values already kept are not noted again.
            val new = newOwnerValues(part.toMap(), expectedNow, stored)
            new.forEach { (k, now) ->
                current[k] = if (k == K_BASS && night && !usesOriginal(c, baseKey)) dayBass(now) else now
                // Motion changed in the TV's own settings: that newer choice replaces the Status sheet's.
                if (k == K_MJC) prefs(c).edit().remove(K_MOTION).apply()
                lines.add("${k.removePrefix("tv_picture_").removePrefix("picture_")} ${want[k] ?: expectedNow[k]}->$now${if (night) " (night)" else ""}")
            }
            if (new.isNotEmpty()) saveOwnerOverrides(c, key, current)
        }
        lastCleanScanMs = System.currentTimeMillis()
        return lines
    }

    /** When picture_mode last changed (set by the service's observer); the TV reloads values then. */
    @Volatile var lastModeChangeMs = 0L

    /** The values [mode] should have right now (tuning + night rules), TV-wide keys included. */
    private fun expected(
        c: Context, mode: Int, night: Boolean = isNight(), evening: Int = if (night) 0 else eveningStep()
    ): Map<String, Int> {
        val baseKey = baseMode(mode)
        val hdr = isHdrMode(mode)
        val original = usesOriginal(c, baseKey)
        val base = (if (original) ORIGINAL else TUNED)[baseKey]
        val out = linkedMapOf<String, Int>()
        // The owner's own values first, so the night rules below still apply on top of them.
        val owner = ownerOverrides(c, baseKey)
        if (base != null && !isDolbyVisionMode(mode)) {
            val baseCal = when {
                original -> FACTORY_CAL
                hdr -> (CALIBRATED[baseKey] ?: emptyMap()).toMutableMap().apply {
                    // HDR EOTF needs full backlight, neutral black floor (49) and local contrast so highlights pop without crushed shadows.
                    put(K_BACKLIGHT, if (baseKey == ENERGY) 75 else 100)
                    put(K_BRIGHTNESS, 49)
                    if (baseKey == MOVIE) put(K_LOCAL_CONTRAST, 2)
                }
                else -> CALIBRATED[baseKey] ?: emptyMap()
            }
            val tuned = merge(base + baseCal, owner)
            tuned.forEach { (k, v) ->
                out[k] = when {
                    k == K_BACKLIGHT && baseKey != ENERGY -> dimmed(v, night, evening, hdr, ownerSet = K_BACKLIGHT in owner)
                    // Warm white at night (less blue, easier on the eyes); Game keeps its colours.
                    k == K_TEMP && night && baseKey != GAME -> 3
                    k == K_MJC -> motionValue(motionChoice(c), v, baseKey == GAME)
                    else -> v
                }
            }
            out[K_AISR] = if (hdr && !original && baseKey == MOVIE) 2 else aisrFor(baseKey, original)
            val naturalSkin = if (original || baseKey == GAME) 0 else 1
            out[K_FLESH_TONE] = naturalSkin
            out[K_DE_CONTOUR] = naturalSkin
        }
        val soundKey = soundProfile(baseKey, newsOn)
        val soundBase = SOUND[soundKey]?.let { if (original) ORIGINAL_SOUND + originalEq(c) else it }
        val soundOwner = if (soundKey == baseKey) owner else ownerOverrides(c, soundKey)
        val eqFree = equalizerIsFree(c)
        soundBase?.let { merge(it, soundOwner) }?.forEach { (k, v) ->
            // One of the TV's own sound styles is on: its equalizer is not ours to change.
            if (k in EQ_KEYS && !eqFree) return@forEach
            out[k] = when {
                original -> v
                k == K_BASS && night -> nightBass(v)
                // Night: even out loud jumps on video modes, and lift dialogue (not Music/Game, so songs stay full-range).
                k == K_LEVELER && night && baseKey != GAME && baseKey != MUSIC -> 1
                k == K_DIALOG && night && baseKey != GAME && baseKey != MUSIC -> maxOf(v, 2)
                else -> v
            }
        }
        // Night eye-comfort in every mode (also User) except Game (no extra colour processing
        // while playing); off again in the daytime.
        out[K_LOW_BLUE] = if (night && baseKey != GAME) 1 else 0
        return out
    }

    private fun equalizerIsFree(c: Context): Boolean = try {
        Settings.Global.getInt(c.contentResolver, K_SOUND_STYLE, 0) == 0
    } catch (_: Exception) {
        false
    }

    private const val K_EQ_BEFORE = "eq_before_liquidtv"

    /** Once, before the first equalizer change: note what the TV had, for "Tuning: Original". */
    private fun rememberEqualizer(c: Context) {
        val p = prefs(c)
        if (p.contains(K_EQ_BEFORE) || !equalizerIsFree(c)) return
        try {
            val now = EQ_KEYS.map { Settings.Global.getInt(c.contentResolver, it) }
            p.edit().putString(K_EQ_BEFORE, now.joinToString(",")).apply()
        } catch (_: Exception) {
            // A band the TV does not report: the values read on 2026-12-22 stand in for it.
        }
    }

    private fun originalEq(c: Context): Map<String, Int> {
        val v = prefs(c).getString(K_EQ_BEFORE, null)?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        return if (v.size == EQ_KEYS.size) EQ_KEYS.zip(v).toMap() else emptyMap()
    }

    private val DOLBY_NAMES = mapOf(
        2 to "Dolby Movie", 3 to "Dolby Music", 4 to "Dolby Game", 5 to "Dolby News",
        8 to "Dolby Standard", 9 to "Dolby Stadium", 10 to "Dolby User"
    )

    /**
     * Short sound summary from the values in use, the owner's own included. Atmos depends on the film
     * and the app, and the TV doesn't tell an app when it is playing: it is only called "ready" in an app
     * that can send it ([atmosApp]), and "off" when switched off.
     */
    fun soundLabel(values: Map<String, Int>, atmosApp: Boolean): String = listOfNotNull(
        DOLBY_NAMES[values[K_SOUND_MODE]] ?: "Dolby Audio",
        when (values[K_DIALOG]) { 1 -> "Voice Low"; 2 -> "Voice Med"; 3 -> "Voice High"; else -> null },
        values[K_BASS]?.takeIf { it != 50 }?.let { "Bass $it" },
        when { values[K_ATMOS] == 0 -> "Atmos off"; atmosApp -> "Atmos ready"; else -> null }
    ).joinToString(" · ")

    fun soundLabel(c: Context, mode: Int): String = soundLabel(expected(c, mode), AutoPictureMode.canSendAtmos(AutoPictureMode.screenApp))

    /** Keys whose live value differs from what [mode] should have, as "key now->want". */
    fun drift(c: Context, mode: Int): List<String> {
        if (currentMode(c) != mode) return emptyList()
        val cr = c.contentResolver
        val want = expected(c, mode)
        val off = want.mapNotNull { (k, v) ->
            val now = try { Settings.Global.getInt(cr, k, Int.MIN_VALUE) } catch (_: Exception) { Int.MIN_VALUE }
            if (now == Int.MIN_VALUE || now == v) null else "${k.removePrefix("tv_picture_").removePrefix("picture_")} $now->$v"
        }
        if (off.isEmpty()) { lastWritten[mode] = want; writtenAtNight[mode] = isNight() }
        return off
    }

    /** Writes the wanted values for [mode] (only those that differ). Call after the TV has loaded the mode. */
    fun applyFor(c: Context, mode: Int) {
        // The picture mode may have changed again while we waited: never write into the wrong mode.
        if (currentMode(c) != mode) return
        val cr = c.contentResolver
        val base = baseMode(mode)
        fixNightLeftovers(c)
        rememberEqualizer(c)
        if (base == MUSIC && !isHdrMode(mode)) {
            if (usesOriginal(c, MUSIC)) restoreUserValues(c) else backupUserValues(c)
        }
        val want = expected(c, mode)
        lastWritten[mode] = want
        writtenAtNight[mode] = isNight()
        want.forEach { (k, v) ->
            try {
                if (Settings.Global.getInt(cr, k, Int.MIN_VALUE) != v) {
                    Settings.Global.putInt(cr, k, v)
                    lastApplyMs = System.currentTimeMillis()
                }
            } catch (_: Exception) {
            }
        }
    }
}
