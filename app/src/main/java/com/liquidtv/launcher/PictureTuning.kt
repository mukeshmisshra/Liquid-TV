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
 * Game) and low blue light "Low"; daytime restores each mode's normal values.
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

    // Hardware slots for HDR10 (14..20), HDR10+ (21..27) and HLG (28..34), in TvSettingsPlus order:
    // [0]=User/Music, [1]=Standard, [2]=Vivid, [3]=Sport, [4]=Movie, [5]=Game, [6]=Energy Saving
    private val SLOT_ORDER = listOf(MUSIC, STANDARD, VIVID, SPORT, MOVIE, GAME, ENERGY)
    private val HDR10_RANGE = 14..20
    private val HDR10PLUS_RANGE = 21..27
    private val HLG_RANGE = 28..34
    private val DOVI_MODES = setOf(5, 6, 13) // 5=DV Bright, 6=DV Dark, 13=DV Vivid

    fun isHdrMode(mode: Int): Boolean = mode in 14..34
    fun isDolbyVisionMode(mode: Int): Boolean = mode in DOVI_MODES

    /** Maps any SDR, HDR10, HDR10+, or HLG hardware slot to its canonical base mode (MOVIE, MUSIC, ...). */
    fun baseMode(mode: Int): Int = when (mode) {
        in HDR10_RANGE -> SLOT_ORDER[mode - 14]
        in HDR10PLUS_RANGE -> SLOT_ORDER[mode - 21]
        in HLG_RANGE -> SLOT_ORDER[mode - 28]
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
        return when (cur) {
            in HDR10_RANGE -> 14 + idx
            in HDR10PLUS_RANGE -> 21 + idx
            in HLG_RANGE -> 28 + idx
            in DOVI_MODES -> when (base) {
                MOVIE, ENERGY -> 6
                VIVID, SPORT -> 13
                else -> 5
            }
            else -> base
        }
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

    /**
     * Sound that suits each picture mode, so picking a picture mode also gives its best sound:
     * Movie = full dynamics (no leveler) with clear dialogue; Sport = stadium feel, commentary
     * lifted; Game = Dolby game mode, nothing that delays or flattens effects; Energy = news-style
     * voice focus; Standard/Vivid = balanced everyday sound. Dolby Atmos stays on everywhere.
     */
    private fun sound(mode: Int, dolbyMode: Int, dialog: Int, virtualizer: Int, leveler: Int, bass: Int = 50) =
        mode to linkedMapOf(
            K_SOUND_MODE to dolbyMode, K_ATMOS to 1, K_DIALOG to dialog,
            K_VIRTUALIZER to virtualizer, K_LEVELER to leveler, K_BASS to bass
        )

    private val SOUND: Map<Int, Map<String, Int>> = mapOf(
        sound(MOVIE, 2, 1, 1, 0, bass = 55),
        sound(STANDARD, 8, 1, 1, 1, bass = 50),
        sound(VIVID, 2, 1, 1, 0, bass = 55),      // Vivid sounds like Movie (user's choice)
        sound(SPORT, 9, 2, 1, 1, bass = 52),
        sound(GAME, 4, 0, 1, 0, bass = 55),
        sound(ENERGY, 5, 2, 0, 1, bass = 48),
        // Music: Dolby Music, wide stage, full dynamics, no dialogue lift, extra bass.
        sound(MUSIC, 3, 0, 1, 0, bass = 65)
    )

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
        val day = expected(c, MUSIC, night = false)
        val night = expected(c, MUSIC, night = true)
        if (live.none { (k, v) -> v != day[k] && v != night[k] }) return
        prefs(c).edit().putString(K_USER_BACKUP, org.json.JSONObject(live as Map<*, *>).toString()).apply()
        android.util.Log.i("LiquidTV_Picture", "Saved User mode values before the Music tuning: $live")
    }

    /** Once, after Music was switched to Original: put the saved User values back. */
    private fun restoreUserValues(c: Context) {
        val p = prefs(c)
        if (!p.getBoolean(K_USER_RESTORE_PENDING, false)) return
        p.edit().putBoolean(K_USER_RESTORE_PENDING, false).apply()
        val saved = p.getString(K_USER_BACKUP, null) ?: return
        try {
            val o = org.json.JSONObject(saved)
            val cr = c.contentResolver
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

    /**
     * The owner changed picture/sound values of [mode] themselves: keep them for good (day and
     * night; the night comfort rules still apply on top). Returns "key old->new" lines.
     */
    fun adoptOwnerValues(c: Context, mode: Int): List<String> {
        if (currentMode(c) != mode) return emptyList()
        val baseKey = baseMode(mode)
        val cr = c.contentResolver
        val want = expected(c, mode, night = false)
        val night = isNight()
        val stored = ownerOverrides(c, baseKey)
        val current = stored.toMutableMap()
        val lines = mutableListOf<String>()
        val tunable = (TUNED[baseKey].orEmpty().keys + CALIBRATED[baseKey].orEmpty().keys + FACTORY_CAL.keys +
            ORIGINAL[baseKey].orEmpty().keys + SOUND[baseKey].orEmpty().keys)
        val expectedNow = expected(c, mode).filterKeys { it in tunable }
        val live = expectedNow.keys.associateWith { k ->
            try { Settings.Global.getInt(cr, k, Int.MIN_VALUE) } catch (_: Exception) { Int.MIN_VALUE }
        }.filterValues { it != Int.MIN_VALUE }
        // At night a capped key (e.g. backlight) differs because of the night rule: the owner's
        // value is still the one to keep. Values already kept are not noted again.
        newOwnerValues(live, expectedNow, stored).forEach { (k, now) ->
            current[k] = now
            lines.add("${k.removePrefix("tv_picture_").removePrefix("picture_")} ${want[k] ?: expectedNow[k]}->$now${if (night) " (night)" else ""}")
        }
        lastCleanScanMs = System.currentTimeMillis()
        if (lines.isNotEmpty()) c.getSharedPreferences(OWNER_PREFS, Context.MODE_PRIVATE).edit()
            .putString("m$baseKey", org.json.JSONObject(current as Map<*, *>).toString()).apply()
        return lines
    }

    /** When picture_mode last changed (set by the service's observer); the TV reloads values then. */
    @Volatile var lastModeChangeMs = 0L

    /** The values [mode] should have right now (tuning + night rules), TV-wide keys included. */
    private fun expected(c: Context, mode: Int, night: Boolean = isNight()): Map<String, Int> {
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
                    k == K_BACKLIGHT && night && baseKey != ENERGY ->
                        minOf(v, if (hdr) NIGHT_HDR_BACKLIGHT else NIGHT_BACKLIGHT)
                    // Warm white at night (less blue, easier on the eyes); Game keeps its colours.
                    k == K_TEMP && night && baseKey != GAME -> 3
                    else -> v
                }
            }
            out[K_AISR] = if (hdr && !original && baseKey == MOVIE) 2 else aisrFor(baseKey, original)
            val naturalSkin = if (original || baseKey == GAME) 0 else 1
            out[K_FLESH_TONE] = naturalSkin
            out[K_DE_CONTOUR] = naturalSkin
        }
        SOUND[baseKey]?.let { merge(it, owner) }?.forEach { (k, v) ->
            out[k] = when {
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

    /** Short sound/voice summary for UI display (matches the TV-wide Dolby values written for [mode]). */
    fun soundLabel(mode: Int, night: Boolean = isNight()): String {
        val m = baseMode(mode)
        val base = when (m) {
            MOVIE, VIVID -> "Dolby Movie · Voice Low · Atmos"
            MUSIC -> "Dolby Music · Bass 65 · Atmos"
            SPORT -> "Dolby Stadium · Voice Med · Atmos"
            GAME -> "Dolby Game · Zero-Delay · Atmos"
            ENERGY -> "Dolby News · Voice Focus · Atmos"
            STANDARD -> "Dolby Standard · Voice Low · Atmos"
            else -> "Dolby Audio"
        }
        return if (night && m != GAME && m != MUSIC) "$base · Night Voice+" else base
    }

    /** Keys whose live value differs from what [mode] should have, as "key now->want". */
    fun drift(c: Context, mode: Int): List<String> {
        if (currentMode(c) != mode) return emptyList()
        val cr = c.contentResolver
        return expected(c, mode).mapNotNull { (k, v) ->
            val now = try { Settings.Global.getInt(cr, k, Int.MIN_VALUE) } catch (_: Exception) { Int.MIN_VALUE }
            if (now == Int.MIN_VALUE || now == v) null else "${k.removePrefix("tv_picture_").removePrefix("picture_")} $now->$v"
        }
    }

    /** Writes the wanted values for [mode] (only those that differ). Call after the TV has loaded the mode. */
    fun applyFor(c: Context, mode: Int) {
        // The picture mode may have changed again while we waited: never write into the wrong mode.
        if (currentMode(c) != mode) return
        val cr = c.contentResolver
        val base = baseMode(mode)
        if (base == MUSIC && !isHdrMode(mode)) {
            if (usesOriginal(c, MUSIC)) restoreUserValues(c) else backupUserValues(c)
        }
        expected(c, mode).forEach { (k, v) ->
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
