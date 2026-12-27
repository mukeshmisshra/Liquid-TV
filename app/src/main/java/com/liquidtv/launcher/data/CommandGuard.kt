package com.liquidtv.launcher.data

import java.text.Normalizer

/**
 * Tells a command to the TV from a question that happens to use the same words. Finding "restart"
 * or "off" anywhere in the text made "IPL kab restart hoga" restart the TV and "what should I add
 * to coffee" switch the ad-block DNS off. Now every word has to belong to the command; anything
 * else goes to Gemini, which can still do it when the owner really asked. No Android types: unit-tested.
 */
object CommandGuard {

    enum class Power { RESTART, OFF }
    enum class AdBlock { ON, OFF, MAX, ADGUARD, CHECK }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFC)
    private val SPLIT = Regex("""[^\p{L}\p{M}\p{N}]+""")

    fun words(text: String): List<String> = norm(text).split(SPLIT).filter { it.isNotBlank() }

    private fun set(vararg s: String): Set<String> = s.map { norm(it) }.toSet()

    private val TV = set("tv", "television", "टीवी", "टेलीविजन", "टेलीविज़न")
    private val RESTART = set("restart", "reboot", "रीबूट", "रिबूट", "रेबूट", "रीस्टार्ट", "रिस्टार्ट")
    private val OFF_THEN_ON = listOf("band karke chalu", "band kar ke chalu", "off karke on", "off kar ke on", "बंद करके चालू", "बंद कर के चालू", "ऑफ करके ऑन").map { norm(it) }
    private val OFF = set("off", "shutdown", "band", "bandh", "बंद", "ऑफ")
    private val OFF_HELPERS = set("shut", "down", "power", "switch", "turn", "screen", "पावर", "स्क्रीन")
    private val ON_HELPERS = set("chalu", "on", "karke", "ke", "चालू", "ऑन", "करके", "के")

    /** Words that add nothing to a command: "zara TV ko abhi band kar do please". */
    private val FILLERS = TV + set(
        "the", "my", "this", "it", "please", "pls", "now", "right", "hey", "ok", "okay", "just", "smart", "android", "device", "system", "launcher", "liquidtv", "liquid",
        "karo", "kar", "do", "kardo", "karna", "kijiye", "dena", "de", "dijiye", "ko", "mera", "mere", "meri", "zara", "jara", "abhi", "jaldi", "turant", "yaar", "bhai", "ji", "phir", "fir", "se", "ek", "baar", "ho", "jao", "ab",
        "को", "करो", "कर", "दो", "करना", "कीजिए", "दीजिए", "मेरा", "मेरे", "मेरी", "ज़रा", "जरा", "अभी", "जल्दी", "तुरंत", "यार", "भाई", "जी", "फिर", "से", "एक", "बार", "हो", "जाओ", "अब", "प्लीज़", "प्लीज"
    )

    /** A word that adds nothing to a command ("zara", "please", "karo", "TV"). */
    fun isFiller(word: String): Boolean = word in FILLERS

    /** The TV itself is to restart or switch off, and nothing else was said. */
    fun power(text: String): Power? {
        val w = words(text)
        val line = w.joinToString(" ")
        val offThenOn = OFF_THEN_ON.any { it in line }
        if (offThenOn || w.any { it in RESTART }) {
            val rest = w.filterNot { it in RESTART || it in FILLERS || (offThenOn && (it in OFF || it in ON_HELPERS)) }
            return if (rest.isEmpty()) Power.RESTART else null
        }
        val shutDown = "shut down" in line
        if (!shutDown && w.none { it in OFF }) return null
        // "band karo" alone names nothing; "power off" and "shut down" can only mean the TV.
        val named = shutDown || w.any { it in TV || it == "shutdown" } || listOf("power off", "switch off", "screen off", norm("पावर ऑफ")).any { it in line }
        return if (named && w.all { it in OFF || it in OFF_HELPERS || it in FILLERS }) Power.OFF else null
    }

    /** The owner's own words are about switching this TV off or restarting it, however they put it. */
    fun mentionsPower(text: String): Boolean {
        val w = words(text)
        val line = w.joinToString(" ")
        if (power(text) != null) return true
        return w.any { it in TV } && (w.any { it in OFF || it in RESTART } || "shut down" in line || OFF_THEN_ON.any { it in line })
    }

    private val YES = set("haan", "han", "ha", "haa", "yes", "yeah", "ok", "okay", "sure", "हाँ", "हां", "जी", "ठीक")

    /** "haan, kar do" said to Gemini's own question. */
    fun isYes(text: String): Boolean = words(text).let { w -> w.isNotEmpty() && w.size <= 5 && w.any { it in YES } && w.all { it in YES || it in FILLERS || it == "hai" || it == norm("है") } }

    private val AD_PHRASES = listOf("adblock", "ad block", "ads block", "add block", "ad blocker", "add blocker", "adblocker", "private dns", "hagezi", "adguard")
    private val AD_WORDS = set("ad", "ads", "add", "विज्ञापन")
    private val AD_AWAY = set("band", "bandh", "hatao", "hata", "hatado", "block", "roko", "rok", "बंद", "हटाओ", "हटा", "रोको")
    private val AD_NAMES = set("adblock", "adblocker", "blocker", "block", "blocking", "shield", "private", "dns", "hagezi", "adguard", "network")
    private val AD_OFF = set("off", "pause", "disable", "ऑफ")
    private val AD_ON = set("on", "chalu", "enable", "start", "lagao", "ऑन", "चालू", "लगाओ")
    private val AD_MAX = set("ultimate", "strict", "max", "maximum")
    private val AD_ASK = set("check", "status", "test", "chal", "raha", "rahe", "hai", "hain", "kya", "is", "working", "kaam", "active", "चेक", "है", "क्या", "चल", "रहा", "रहे")
    private val AD_FILLERS = set("mode", "me", "mein", "par", "pe", "wala", "level", "protection", "turn", "switch", "to", "use", "में", "पर", "मोड")

    /** A command about the TV's ad blocking; null for anything else, questions about ad blockers included. */
    fun adBlock(text: String): AdBlock? {
        val w = words(text)
        val line = w.joinToString(" ")
        val named = AD_PHRASES.any { " $it" in " $line" }
        if (!named) {
            // "ads band karo" asks for fewer ads: show how the shield is doing, change nothing.
            val away = w.any { it in AD_WORDS } && w.any { it in AD_AWAY }
            return if (away && w.all { it in AD_WORDS || it in AD_AWAY || it in FILLERS || it in AD_FILLERS || it == "saare" || it == "sab" || it == norm("सारे") || it == norm("सब") }) AdBlock.CHECK else null
        }
        val known = w.all { it in AD_NAMES || it in AD_WORDS || it in AD_AWAY || it in AD_OFF || it in AD_ON || it in AD_MAX || it in AD_ASK || it in AD_FILLERS || it in FILLERS }
        if (!known) return null
        return when {
            // Asking how it is changes nothing ("ad block on hai kya").
            w.any { it in AD_ASK } -> AdBlock.CHECK
            w.any { it in AD_OFF } -> AdBlock.OFF
            w.any { it in AD_MAX } -> AdBlock.MAX
            "adguard" in w -> AdBlock.ADGUARD
            w.any { it in AD_ON } -> AdBlock.ON
            else -> AdBlock.CHECK
        }
    }

    // ---------- what an answer from Gemini may do ----------

    /** The TV actions Gemini is told about in its instructions, and no others. */
    val MODEL_ACTIONS = setOf(
        "SETTINGS_WIFI", "SETTINGS_BLUETOOTH", "SETTINGS_DISPLAY", "SETTINGS_SOUND", "VOL_UP", "VOL_DOWN", "MUTE", "UNMUTE",
        "BOOST_RAM", "ADBLOCK_CHECK", "CINEMA", "THEME_GOOGLE", "NEXT_WALLPAPER", "GOOGLE_AMBIENT", "SLEEP_30", "TV_RESTART", "TV_POWER_OFF", "DEFAULT_APPS"
    )

    /**
     * May [tag], found in Gemini's answer, run? The answer can carry text from web pages, so only the
     * known actions, and power only when the owner spoke of it now ([asked]) or said yes to it ([before]).
     */
    fun allows(tag: String, asked: String, before: String?): Boolean = when (tag) {
        !in MODEL_ACTIONS -> false
        "TV_RESTART", "TV_POWER_OFF" -> mentionsPower(asked) || (isYes(asked) && before != null && mentionsPower(before))
        "SLEEP_30" -> SpokenRequest.maySleep(asked, before)
        else -> true
    }

    private val RULE_WORDS = set(
        "baje", "bje", "roz", "roj", "daily", "every", "har", "hamesha", "always", "never", "kabhi", "mat", "rule", "niyam", "remind", "reminder", "yaad", "dila", "alarm", "am", "pm", "baad", "after",
        "subah", "shaam", "sham", "raat", "dopahar", "night", "morning", "evening", "minute", "ghante", "hour", "keep", "notification", "notifications",
        "बजे", "रोज़", "रोज", "हर", "हमेशा", "कभी", "मत", "नियम", "याद", "अलार्म", "बाद", "सुबह", "शाम", "रात", "दोपहर", "मिनट", "घंटे"
    )

    /** The owner's own words can be a standing rule or a reminder, so a [RULE:] in the answer may be kept. */
    fun mayBeRule(asked: String, before: String?): Boolean = words(asked).any { it in RULE_WORDS } || (isYes(asked) && before != null && words(before).any { it in RULE_WORDS })

    /** Text from the web, with nothing in it that the app could read as one of Gemini's own tags. */
    fun plainWebText(text: String): String = text.replace('[', '(').replace(']', ')')
}
