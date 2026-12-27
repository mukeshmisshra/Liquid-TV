package com.liquidtv.launcher.data

/**
 * Jarvis and Friday's notes in plain Hindi for the owner. The notebook itself stays technical (the
 * agents read it); here a known note becomes one simple line and anything else is left out rather
 * than shown as jargon.
 */
object OwnerReport {

    private fun rule(line: String, vararg words: String) = words.toList() to line

    // First match wins, so the specific ones come first.
    private val DONE = listOf(
        rule("आपकी चुनी हुई पिक्चर सेटिंग याद रखी", "kept owner's picture"),
        rule("पिक्चर की सेटिंग वापस ठीक की", "picture tuning restored"),
        rule("रिमोट के mic और picture बटन फिर चालू किए", "remote service restarted"),
        rule("Auto picture mode फिर चालू किया", "media listener rebound"),
        rule("आज के लिए नई फ़िल्में और शो चुने", "genre movies updated", "fresh picks"),
        rule("ट्रेंडिंग शो की लिस्ट ताज़ा की", "trending"),
        rule("आवाज़ पहचानने की गड़बड़ी की जाँच की", "voice"),
        rule("Wi-Fi को जुड़ा रखा", "wi-fi", "wifi"),
        rule("Ad blocking फिर चालू की", "adblock turned back on")
    )

    private val PENDING = listOf(
        rule("mic की permission बंद है, इसलिए आवाज़ से कुछ नहीं होगा", "mic_permission"),
        rule("Gemini की key नहीं डाली गई है", "no_gemini_key"),
        rule("mic से आवाज़ पहचानने में गड़बड़ी हो रही है", "voice_errors"),
        rule("रिमोट के mic और picture बटन काम नहीं कर रहे", "remote_service"),
        rule("Auto picture mode बंद पड़ा है", "media_watch"),
        rule("पिक्चर की सेटिंग बार-बार बदल रही है", "picture_drift"),
        rule("TV की storage भर रही है", "low_storage"),
        // Before "low_ram", which is also a part of its name.
        rule("TV की memory कम पड़ने से LiquidTV बार-बार बंद हुआ", "app_killed_low_ram"),
        rule("TV की memory कम पड़ रही है", "low_ram"),
        rule("Wi-Fi जुड़ा है पर internet नहीं चल रहा", "wifi_no_internet"),
        rule("LiquidTV अटक गया था", "app_froze"),
        rule("LiquidTV अचानक बंद हुआ था", "app_crash")
    )

    // A bug gone from Friday's scan. Her own repairs are told by the fix itself, so only the ones
    // that ended some other way are here.
    private val OVER = listOf(
        rule("Wi-Fi पर internet फिर चलने लगा", "wifi_no_internet"),
        rule("TV की storage में फिर जगह है", "low_storage", "storage_filling"),
        rule("mic की गड़बड़ी अब नहीं है", "voice_errors")
    )

    private val CLEANED = Regex("""cleaned \d+ old cache files \((\d+) ?mb\)""")
    private val FREED = Regex("""background apps closed \((\d+)->(\d+)mb""")
    private val CACHES = Regex("""cleared other apps' cache files \((\d+) ?mb\)""")
    private val RESTARTED = Regex("""Restarted stuck app: (.+)$""")
    private val TROUBLED = Regex("""APP_TROUBLE: \[([^\]]+)]""")
    private val SINCE = Regex("""just before it (.+?) was (updated|installed)""")
    private val UNUSUAL = mapOf(
        "FREE_RAM" to "TV की memory सामान्य से कम रह रही है",
        "LATENESS" to "TV सामान्य से धीमा चल रहा है",
        "LATENCY" to "Internet सामान्य से धीमा चल रहा है",
        "SPEED" to "Internet सामान्य से धीमा चल रहा है",
        "STORAGE_USED" to "TV की storage एक ही दिन में बहुत भरी",
        "APP_TROUBLE" to "Apps सामान्य से ज़्यादा अटक या बंद हो रहे हैं"
    )

    /** "TV सामान्य से धीमा चल रहा है (YouTube के update के बाद से)": only what was seen, not a verdict. */
    private fun unusual(note: String): String? {
        val line = UNUSUAL.entries.firstOrNull { "UNUSUAL_${it.key}:" in note }?.value ?: return null
        val since = SINCE.find(note) ?: return line
        return "$line (${since.groupValues[1]} ${if (since.groupValues[2] == "updated") "के update" else "install होने"} के बाद से)"
    }

    /** The open notes worth a card on screen; the rest waits for the report. */
    fun notice(note: String): String? {
        val id = BugLedger.idIn(note) ?: return null
        val say = pending(note) ?: return null
        val todo = when {
            id == "APP_TROUBLE" -> " Play Store में उसका update देख लें।"
            id == "MIC_PERMISSION" || id == "STORAGE_FILLING" || id == "PICTURE_DRIFT_REPEATING" || id.startsWith("UNUSUAL_") -> ""
            else -> return null
        }
        return "$say।$todo"
    }

    private val FILLING = Regex("""storage_filling:.*?\bin (\d+) days?""")

    private fun match(rules: List<Pair<List<String>, String>>, note: String): String? {
        val n = note.lowercase()
        return rules.firstOrNull { (words, _) -> words.any { it in n } }?.second
    }

    /** What a finished note means to the owner, or null when it isn't worth telling (a clean scan, a failed try). */
    fun done(note: String): String? {
        val n = note.lowercase()
        if ("still down" in n || "0 found" in n || "crashes noted" in n) return null
        // Taken off the list by the owner: that is not a repair.
        if ("[jarvis & friday] completed:" in n) return null
        if ("completed: bug" in n) return match(OVER, note)
        RESTARTED.find(note)?.let { return "${it.groupValues[1].trim()} अटक गया था, उसे दोबारा खोला" }
        if ("took back" in n) return "अपना एक बदलाव वापस लिया, क्योंकि उसके बाद apps ज़्यादा अटके"
        if ("owner undid" in n) return "आपकी बदली हुई setting वैसी ही रहने दी"
        CACHES.find(n)?.let { return "apps की फ़ालतू फ़ाइलें हटाकर ${it.groupValues[1]} MB जगह बनाई" }
        // Cleaning and memory are told with what was measured, and only when it came to something.
        CLEANED.find(n)?.let { m -> return m.groupValues[1].toInt().takeIf { it >= 5 }?.let { "पुरानी फ़ाइलें हटाकर $it MB जगह बनाई" } }
        FREED.find(n)?.let { m ->
            return (m.groupValues[2].toInt() - m.groupValues[1].toInt()).takeIf { it >= 10 }?.let { "बंद पड़े apps हटाकर $it MB memory खाली की" }
        }
        if ("optimized tv" in n || "helped friday" in n) {
            return match(DONE.filter { (words, _) -> words.any { it.startsWith("wi-fi") || it.startsWith("adblock") } }, note)
        }
        return match(DONE, note)
    }

    /**
     * What an open note means to the owner, or null for the agents' own chores: only Friday's "Bug <ID>:"
     * notes are faults she found and crosses off when they are gone. A chore that merely had the word
     * "voice" in it told the owner for days that the mic was failing.
     */
    fun pending(note: String): String? {
        if (BugLedger.idIn(note) == null) return null
        FILLING.find(note.lowercase())?.let { m ->
            val days = m.groupValues[1].toInt()
            return if (days <= 1) "TV की storage एक-दो दिन में भर जाएगी" else "TV की storage करीब $days दिन में भर जाएगी"
        }
        TROUBLED.find(note)?.let { return "${it.groupValues[1]} बार-बार अटक या बंद हो रहा है" }
        return unusual(note) ?: match(PENDING, note)
    }
}
