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
        sound(MOVIE, 2, 1, 1, 0),
        sound(STANDARD, 8, 1, 1, 1),
        sound(VIVID, 2, 1, 1, 0),      // Vivid sounds like Movie (user's choice)
        sound(SPORT, 9, 2, 1, 1),
        sound(GAME, 4, 0, 1, 0),
        sound(ENERGY, 5, 2, 0, 1),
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
        SPORT to profile(100, 60, 55, 6, 2, 2, 2, 2, 0, 0, 1, 1, 2),
        VIVID to profile(100, 70, 55, 6, 1, 2, 2, 2, 0, 0, 1, 1, 2),
        STANDARD to profile(100, 50, 50, 5, 2, 2, 1, 2, 0, 0, 1, 1, 1),
        GAME to profile(100, 50, 55, 3, 2, 2, 0, 1, 0, 1, 0, 0, 1),
        ENERGY to profile(60, 50, 50, 5, 3, 2, 1, 1, 0, 0, 1, 1, 1),
        // Music videos: neutral white, richer colour for stage lights, punchy but not clipped,
        // light sharpening, low motion smoothing (most clips are 24/30 fps).
        MUSIC to profile(100, 55, 58, 4, 2, 2, 1, 2, 0, 0, 1, 1, 1)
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
    private val FACTORY_CAL = mapOf(K_BRIGHTNESS to 50, K_GAIN_R to 50, K_GAIN_G to 50, K_GAIN_B to 50)
    private val CALIBRATED: Map<Int, Map<String, Int>> = mapOf(
        // Movie, checked on its own in a dim room: backlight 80 (at 100 the LCD glow turned black
        // grey), brightness 41 (darkest bar faint), contrast 48 (fewer tinted near-white bars than
        // at 55, all 7 still distinct), and a lighter warm-white correction than Standard.
        MOVIE to mapOf(K_BACKLIGHT to 80, K_BRIGHTNESS to 41, K_CONTRAST to 48,
            K_GAIN_R to 48, K_GAIN_G to 49, K_GAIN_B to 52),
        STANDARD to mapOf(K_BRIGHTNESS to 43, K_CONTRAST to 55) + NEUTRAL_WB,
        VIVID to mapOf(K_BRIGHTNESS to 43),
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
        mode == MOVIE -> 1
        mode == GAME -> 0
        else -> 3
    }

    private const val NIGHT_BACKLIGHT = 75

    /** Test hook only (adb broadcast): null = follow the clock. */
    @Volatile var forceNight: Boolean? = null

    fun isNight(now: Calendar = Calendar.getInstance()): Boolean {
        forceNight?.let { return it }
        val h = now.get(Calendar.HOUR_OF_DAY)
        return h >= 22 || h < 6
    }

    fun isManaged(mode: Int) = TUNED.containsKey(mode)

    private fun prefs(c: Context) = c.getSharedPreferences("picture_tuning", Context.MODE_PRIVATE)

    fun usesOriginal(c: Context, mode: Int) = prefs(c).getBoolean("orig_$mode", false)

    /**
     * [restoreUserValues]: for Music, switching to Original also puts back the User values saved before
     * the Music tuning overwrote them (on the next [applyFor]). tvpicture passes false: it writes its
     * own recipe right after.
     */
    fun setUsesOriginal(c: Context, mode: Int, original: Boolean, restoreUserValues: Boolean = true) {
        val e = prefs(c).edit().putBoolean("orig_$mode", original)
        if (mode == MUSIC) e.putBoolean(K_USER_RESTORE_PENDING, original && restoreUserValues)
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
        val cr = c.contentResolver
        val want = expected(c, mode, night = false)
        val night = isNight()
        val stored = ownerOverrides(c, mode)
        val current = stored.toMutableMap()
        val lines = mutableListOf<String>()
        val tunable = (TUNED[mode].orEmpty().keys + CALIBRATED[mode].orEmpty().keys + FACTORY_CAL.keys +
            ORIGINAL[mode].orEmpty().keys + SOUND[mode].orEmpty().keys)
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
            .putString("m$mode", org.json.JSONObject(current as Map<*, *>).toString()).apply()
        return lines
    }

    /** When picture_mode last changed (set by the service's observer); the TV reloads values then. */
    @Volatile var lastModeChangeMs = 0L

    /** The values [mode] should have right now (tuning + night rules), TV-wide keys included. */
    private fun expected(c: Context, mode: Int, night: Boolean = isNight()): Map<String, Int> {
        val original = usesOriginal(c, mode)
        val base = (if (original) ORIGINAL else TUNED)[mode]
        val out = linkedMapOf<String, Int>()
        // The owner's own values first, so the night rules below still apply on top of them.
        val owner = ownerOverrides(c, mode)
        if (base != null) {
            val tuned = merge(if (original) base + FACTORY_CAL else base + (CALIBRATED[mode] ?: emptyMap()), owner)
            tuned.forEach { (k, v) ->
                out[k] = when {
                    k == K_BACKLIGHT && night && mode != ENERGY -> minOf(v, NIGHT_BACKLIGHT)
                    // Warm white at night (less blue, easier on the eyes); Game keeps its colours.
                    k == K_TEMP && night && mode != GAME -> 3
                    else -> v
                }
            }
            out[K_AISR] = aisrFor(mode, original)
        }
        SOUND[mode]?.let { merge(it, owner) }?.forEach { (k, v) ->
            out[k] = when {
                // Night: even out loud scenes and keep dialogue clear (not while gaming).
                k == K_LEVELER && night && mode != GAME -> 1
                k == K_DIALOG && night && mode != GAME -> maxOf(v, 2)
                else -> v
            }
        }
        // Night eye-comfort in every mode (also User) except Game (no extra colour processing
        // while playing); off again in the daytime.
        out[K_LOW_BLUE] = if (night && mode != GAME) 1 else 0
        return out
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
        if (mode == MUSIC) {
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
