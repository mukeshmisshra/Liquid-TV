package com.liquidtv.launcher.data

import kotlin.math.roundToInt

/**
 * What a spoken sentence asks for, judged by all its words and not by one of them found somewhere:
 * "Prime Video kholo" went to YouTube for the word "video", "India ka match kitne baje hai" got the
 * clock, and "how to boost immunity" freed the TV's memory. No Android types: unit-tested.
 */
object SpokenRequest {

    private fun w(line: String): Set<String> = CommandGuard.words(line).toSet()
    private fun words(text: String) = CommandGuard.words(text)
    private fun line(text: String) = " ${words(text).joinToString(" ")} "

    // ---------- question or command ----------

    private val ASKING = w(
        "how what whats why who whom whose which when where kaise kaisa kaisi kyun kyon kyu kaun kaunsa kaunsi kab kahan matlab meaning " +
            "कैसे कैसा कैसी क्यों क्यूँ कौन कौनसा कौनसी कब कहाँ कहां मतलब"
    )
    private val WHAT = w("kya क्या")
    private val CAN = w("can could will would please sakte sakta sakti doge dogi सकते सकता सकती दोगे दोगी")

    /** Something is asked, not ordered. "Kya tum RAM free kar sakti ho" is still an order. */
    fun isQuestion(text: String): Boolean {
        val said = words(text)
        if (said.any { it in ASKING }) return true
        return (said.any { it in WHAT } || text.trim().endsWith("?")) && said.none { it in CAN }
    }

    // ---------- time and weather ----------

    private val TIME_ASKED = listOf("what time", "time kya", "kitne baje", "kya time", "what date", "tarikh", "today s date", "aaj kya din", "what day")
    private val TIME_WORDS = w(
        "what whats time is it s the now right current date day today tell me and kya kitne baje baj rahe raha rahi hai hain hua ho gaya gaye " +
            "tarikh tareekh aaj din abhi ki ka kaun kaunsa kaunsi si sa konsa batao bata batana bataiye samay aur"
    )

    /** Today's date or the time now, and nothing else ("Diwali ki tarikh" is a question for Gemini). */
    fun asksTime(text: String): Boolean {
        val said = line(text)
        return TIME_ASKED.any { " $it " in said } && words(text).all { it in TIME_WORDS || CommandGuard.isFiller(it) }
    }

    private val WEATHER = w("mausam mosam weather temperature forecast")
    /** Also said about a person, a drink or a song, so a place has to be marked as one. */
    private val WEATHER_FEEL = w("barish baarish thandi thand garmi sardi")
    private val NOT_WEATHER = w(
        "gaana gaane gana gane song songs music movie film series video show chalao chala bajao baja sunao play watch lagao recipe banane banate banaye " +
            "skin cream drink khana khaye pina piye kapde kyun kyon why hota hoti hote chahiye body normal fever bukhar oven fridge ac cook bake " +
            "sun moon mars earth planet vibhag department app kholo open vacation chutti chuttiyan hisaab"
    )
    private val PLACE_BEFORE = w("in at of for")
    private val PLACE_AFTER = w("me mein main ka ki ke par में का की के पर")

    /** The weather here or in [place] (the words left when the weather words are taken out). */
    fun asksWeather(text: String, place: String): Boolean {
        val said = words(text)
        val sure = said.any { it in WEATHER }
        if (!sure && said.none { it in WEATHER_FEEL }) return false
        if (said.any { it in NOT_WEATHER }) return false
        val named = words(place)
        if (named.isEmpty()) return true
        val from = said.indexOf(named.first())
        val to = from + named.size
        if (named.size > 3 || from < 0 || to > said.size || said.subList(from, to) != named) return false
        val before = said.getOrNull(from - 1)
        val after = said.getOrNull(to)
        if (before in PLACE_BEFORE || after in PLACE_AFTER) return true
        return sure && (before in WEATHER || after in WEATHER || ((from == 0 || to == said.size) && named.size <= 2 && before != "to"))
    }

    // ---------- sleep timer ----------

    sealed class Sleep {
        object Cancel : Sleep()
        /** No usable time was said: show the choices. */
        object Choose : Sleep()
        data class After(val minutes: Int) : Sleep()
    }

    private val SLEEP = w("sleep timer स्लीप टाइमर")
    private val SLEEP_OFF = w("cancel stop hatao hata remove radd कैंसल हटाओ हटा रद्द")
    private val SLEEP_BAND = w("band off बंद ऑफ")
    private val HOURS = w("hour hours hr hrs ghanta ghante ghanton घंटा घंटे घण्टा घण्टे")
    private val MINUTES = w("minute minutes min mins minat मिनट")
    private val HALF = w("half aadha aadhe adha adhe आधा आधे")
    private val AND_HALF = w("dedh derh डेढ़ डेढ")
    private val TWO_HALF = w("dhai dhaai ढाई")
    private val NUMBERS: Map<String, Int> = listOf(
        1 to "one a an ek एक", 2 to "two do दो", 3 to "three teen tin तीन", 4 to "four char chaar चार", 5 to "five paanch panch पांच पाँच",
        6 to "six chhe che छह छः", 7 to "seven saat सात", 8 to "eight aath आठ", 9 to "nine nau नौ", 10 to "ten das दस", 11 to "eleven gyarah ग्यारह",
        12 to "twelve barah बारह", 15 to "fifteen pandrah पंद्रह पन्द्रह", 20 to "twenty bees बीस", 25 to "pachees pachis पच्चीस", 30 to "thirty tees तीस",
        40 to "forty chalis chalees चालीस", 45 to "paintalis paintalees पैंतालीस", 50 to "fifty pachaas pachas पचास", 60 to "sixty saath साठ",
        90 to "ninety nabbe नब्बे"
    ).flatMap { (n, ws) -> words(ws).map { it to n } }.toMap()
    private val SLEEP_FILLERS = w("set lagao laga lagana for after baad in mein me ka ki ke start mode a an the and aur shuru chalu on open kholo show dikhao clock बाद में का की के लगाओ लगा चालू और")

    fun sleep(text: String): Sleep? {
        if (words(text).none { it in SLEEP } || isQuestion(text)) return null
        val said = words(inMinutes(text))
        val known = said.all {
            it in SLEEP || it in SLEEP_OFF || it in SLEEP_BAND || it in HOURS || it in MINUTES || it in HALF || it in AND_HALF || it in TWO_HALF ||
                it in NUMBERS || it.toIntOrNull() != null || it in SLEEP_FILLERS || CommandGuard.isFiller(it)
        }
        if (!known) return null
        if (said.any { it in SLEEP_OFF }) return Sleep.Cancel
        val minutes = minutes(said)
        return when {
            // "Timer band karo", but "30 minute ka timer, phir TV band karo" sets one.
            minutes == null -> if (said.any { it in SLEEP_BAND }) Sleep.Cancel else Sleep.Choose
            minutes in 1..MAX_SLEEP_MIN -> Sleep.After(minutes)
            else -> Sleep.Choose
        }
    }

    const val MAX_SLEEP_MIN = 12 * 60

    /** "1.5 hours", "1:30" and "30min" as plain words and minutes. */
    private fun inMinutes(text: String): String = text.lowercase()
        .replace(Regex("""(\d+\.\d+)\s*(hours?|hrs?|ghant[ae]|घंट[ाे])""")) { m -> "${(m.groupValues[1].toDouble() * 60).roundToInt()} minute" }
        .replace(Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)""")) { m -> "${m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()} minute" }
        .replace(Regex("""(\d)(\p{L})"""), "$1 $2")

    private fun minutes(said: List<String>): Int? {
        fun number(s: String?) = s?.toIntOrNull() ?: NUMBERS[s]
        var total = 0
        var found = false
        for (i in said.indices) {
            val unit = when (said[i]) { in HOURS -> 60; in MINUTES -> 1; else -> continue }
            val before = said.getOrNull(i - 1)
            val value: Double = when {
                // "One and a half hours", then "half an hour".
                before in HALF && said.getOrNull(i - 2) in setOf("a", "and") ->
                    (number(said.getOrNull(if (said.getOrNull(i - 2) == "a") i - 4 else i - 3)) ?: 0) + 0.5
                before in HALF || (before in setOf("a", "an") && said.getOrNull(i - 2) in HALF) -> 0.5
                before in AND_HALF -> 1.5
                before in TWO_HALF -> 2.5
                else -> {
                    val n = number(before) ?: continue
                    val tens = NUMBERS[said.getOrNull(i - 2)] ?: 0
                    (if (tens >= 20 && tens % 10 == 0 && n < 10 && before?.toIntOrNull() == null) tens + n else n).toDouble()
                }
            }
            total += (value * unit).roundToInt()
            // "1 hour 30"
            if (unit == 60 && said.getOrNull(i + 2) !in MINUTES) total += said.getOrNull(i + 1)?.toIntOrNull() ?: 0
            found = true
        }
        // A number without a unit is minutes, in digits only: "do" is also "laga do".
        return if (found) total else said.firstNotNullOfOrNull { it.toIntOrNull() }
    }

    // ---------- short commands ----------

    private val HOME_WORDS = w("for you home screen page go to open show tab kholo khol dikhao dikha chalo chal le par pe wapas back main")

    fun goesHome(text: String): Boolean {
        val said = words(text)
        return (" for you " in line(text) || "home" in said) && said.all { it in HOME_WORDS || CommandGuard.isFiller(it) } && !isQuestion(text)
    }

    private val BOOST_WORDS = w("boost booster free clean clear ram memory speed up performance khali saaf fast tez")

    fun boostsMemory(text: String): Boolean {
        val said = words(text)
        val asked = said.any { it == "boost" || it == "booster" } ||
            (said.any { it == "ram" || it == "memory" } && said.any { it in setOf("free", "clean", "clear") })
        return asked && said.all { it in BOOST_WORDS || CommandGuard.isFiller(it) || it in CAN || it in WHAT || it == "tum" } && !isQuestion(text)
    }

    private val RESET = w("reset clear")
    private val RESET_WORDS = w(
        "default defaults defult app apps application applications all saare sare sab sabhi gemini setting settings saved reset clear ka ki ke " +
            "music audio song trailer browser web file files playback player video streaming media"
    )

    /** The default apps are to be forgotten; "how do I reset my default browser on Windows" is not that. */
    fun resetsDefaults(text: String): Boolean {
        val said = words(text)
        return said.any { it in RESET } && said.all { it in RESET_WORDS || CommandGuard.isFiller(it) } && !isQuestion(text)
    }

    // ---------- apps ----------

    /** The words around an app's name in "Netflix par chalao", "open the VLC app please". */
    private val AROUND_APP = w(
        "open launch start run kholo khol chalu chalao chala lagao laga dikhao dikha karo karna kar app apps application pe par on me mein main ka ki ke wala wali show play watch jao chalo le " +
            "pin unpin uninstall delete remove hatao hata from home dock to खोलो खोल चलाओ चला लगाओ लगा दिखाओ पर में ऐप एप"
    )

    /** [text] without the words around an app's name; what is left should be the name alone. */
    fun appCore(text: String): String = words(text).filterNot { it in AROUND_APP || CommandGuard.isFiller(it) }.joinToString(" ")

    /** [text] names the app called [label] and nothing more ("netflix par dark" also names a title). */
    fun namesOnly(text: String, label: String): Boolean {
        val name = words(label)
        val said = words(text)
        if (name.isEmpty() || " ${name.joinToString(" ")} " !in " ${said.joinToString(" ")} ") return false
        return said.all { it in name || it in AROUND_APP || CommandGuard.isFiller(it) }
    }

    fun stripLaunchVerbs(q: String): String =
        q.replace(Regex("\\b(open|launch|start|run|kholo|khol|chalu|chalao|lagao|karo|karna|kar|do|please|pls|plz|bhai|app|application|ko|the|my|tv)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private const val STREAMERS = "netflix|jio ?hotstar|hotstar|amazon prime video|amazon prime|prime video|prime|sony ?liv|zee ?5|net ?mirror"
    private val ON_STREAMER = Regex("""\bon\s+(?:$STREAMERS)\b|\b(?:$STREAMERS)\s+(?:pe|par|mein|me|app)\b""")
    private val APP_NAMES_WITH_CUES = Regex("""\b(?:$STREAMERS|youtube music|amazon music)\b""")
    private val YOUTUBE_APPS = setOf("youtube", "youtube tv", "youtube music", "smarttube", "smart tube", "smarttube beta", "snaptube")
    private val SONG_OR_VIDEO = Regex("""\b(song|songs|gaana|gana|gaane|gane|geet|music|audio|bhajan|rap|track|video|lofi)\b""")

    /** [q] with "on Netflix" and "Hotstar par" taken out. */
    fun withoutStreamer(q: String): String = q.replace(ON_STREAMER, " ").replace(Regex("\\s+"), " ").trim()

    /** A song or video to play on YouTube at once. [appNames]: the installed apps' names, lower case. */
    fun playsOnYouTube(q: String, appNames: Collection<String> = emptyList()): Boolean {
        if (q.contains("trailer") || q.contains("setting")) return false
        if (q.contains("joke") || q.contains("kahani") || q.contains("story") || q.contains("shayari") ||
            q.contains("haal") || q.contains("suggest") || q.contains("recommend") || q.endsWith("?")
        ) return false
        val bare = stripLaunchVerbs(q)
        if (bare in YOUTUBE_APPS || bare in appNames) return false
        val onYouTube = q.contains("on youtube") || q.contains("youtube pe") || q.contains("youtube par") || q.contains("youtube mein") || q.contains("youtube me")
        if (!onYouTube && ON_STREAMER.containsMatchIn(q)) return false
        // "Prime Video" and "YouTube Music" are names, not a video or music asked for.
        val rest = q.replace(APP_NAMES_WITH_CUES, " ")
        val cue = SONG_OR_VIDEO.containsMatchIn(rest)
        val hasPlayVerb = q.startsWith("play ") || q.contains("play ") || q.contains("watch ") ||
            q.contains("chalao") || q.contains("lagao") || q.contains("sunao") || q.contains("bajao") || q.contains("kholo")
        return (cue || onYouTube) && hasPlayVerb
    }

    // ---------- titles ----------

    /** Words in a request for a title that are not part of the title. */
    private val AROUND_TITLE = w(
        "play chalao chala chalu lagao laga dikhao dikha kholo khol open watch dekho dekhna dekhni dekhne dekhu dekhenge dekh start shuru resume " +
            "trailer movie film picture series serial show season episode part video full hd dubbed web tv " +
            "on in pe par me mein the a an of and ka ki ke ko se hai hain please pls karo kar do de dena add save to watchlist list wala wali wale mujhe zara jara abhi aaj raat " +
            "netflix prime hotstar jiohotstar jio amazon youtube sonyliv sony liv app hindi english main mai hum hun hoon hu chahta chahti chahiye bhai yaar koi ek " +
            "kya kaisi kaisa kaise kaun kab kahan kitni kitna about baare batao bata bataiye rating review story cast what how who is it i want for tell can you " +
            "चलाओ चला लगाओ लगा दिखाओ दिखा देखना देखनी मूवी फिल्म फ़िल्म सीरीज सीरीज़ का की के को है पर में दो करो मुझे"
    )

    /** The words of [query] that must be the title's own; "season 2" and "episode 4" are not. */
    fun titleWords(query: String): Set<String> =
        words(query.lowercase().replace(Regex("""\b(season|episode|part|सीज़न|सीजन)\s*\d+"""), " ")).filter { it !in AROUND_TITLE }.toSet()

    private fun plain(title: String): List<String> = words(title.lowercase().replace(Regex("[’']s(?!\\p{L})"), "s"))

    /** Every word asked for is in [title] (or is its [year]): "dark matter" is not "Dark". */
    fun coversTitle(query: String, title: String, year: Int = 0): Boolean {
        val asked = titleWords(query.lowercase().replace(Regex("[’']s(?!\\p{L})"), "s"))
        if (asked.isEmpty()) return line(title).let { it.isNotBlank() && it in line(query) }
        val own = plain(title).toSet()
        return asked.all { it in own || it == year.toString() } && asked.any { it in own }
    }

    private val ANY = w("something anything any some good best top new latest nice acchi achhi accha achha achchi badhiya mast naya nayi nai kuch suggest recommend jaisi jaisa like")

    /** Only a kind of film is asked for ("koi acchi comedy chalao"), so any title of that kind will do. */
    fun asksForKind(query: String, kinds: Set<String>): Boolean {
        val asked = titleWords(query).filter { it !in ANY }
        return asked.isNotEmpty() && asked.all { it in kinds }
    }

    // ---------- what an answer from Gemini may do ----------

    private val PLAY = w(
        "play chalao chala chalu lagao laga dikhao dikha start shuru watch dekhna dekhni dekhte dekhenge dekhunga dekhungi dekhu dekho sunao suna bajao baja resume continue " +
            "चलाओ चला चलाना चालू लगाओ लगा लगाना दिखाओ दिखा शुरू देखना देखनी देखते देखेंगे देखूँगा देखूंगा देखूँगी देखूंगी सुनाओ सुना बजाओ बजा प्ले"
    )
    private val OPEN = PLAY + w("open kholo khol kholna launch search find dhundo dhundho dhoondo khojo खोलो खोल खोलना ओपन सर्च ढूंढो ढूँढो ढूंढ खोजो")
    private val ADD = w("add save jodo jod daal daalo dalo watchlist list rakho rakh जोड़ो जोड़ डालो डाल वॉचलिस्ट लिस्ट रखो सेव ऐड")
    private val OFFER = w("play open add search chala laga khol jod daal dikha चल लग खोल जोड़ डाल दिखा ढूं ढूँ")

    /**
     * May the answer's [PLAY], [OPEN_APP], [SEARCH] or [WATCHLIST_ADD] tag run? Only when the owner's own
     * words ask for it, or say yes to an offer ([before]): the answer can carry a web page's text.
     */
    fun mayDo(kind: String, asked: String, before: String?): Boolean {
        val said = words(asked)
        val own = when (kind) { "PLAY" -> PLAY; "OPEN_APP", "SEARCH" -> OPEN; "WATCHLIST_ADD" -> ADD; else -> return false }
        return said.any { it in own } || saysYesTo(asked, before) { b -> OFFER.any { b.startsWith(it) } }
    }

    private val SELF = w(
        "i m my me mine we our us remember forget yaad bhool bhul mujhe mujhko mera meri mere main mai hum humein hamara hamare hamari humara pasand naam name like love hate prefer galat nahi nahin " +
            "मैं मुझे मुझको मेरा मेरी मेरे हम हमें हमारा हमारी हमारे याद भूल पसंद नाम ग़लत गलत नहीं"
    )

    /** The owner spoke about themselves, so the answer's [REMEMBER] and [FORGET] tags may be kept. */
    fun mayRemember(asked: String, before: String?): Boolean = words(asked).any { it in SELF } || saysYesTo(asked, before) { it in SELF }

    private val SLEEP_TALK = SLEEP + HOURS + MINUTES + w("so sone sona soyenge neend baad band off बाद बंद सो सोने सोना नींद")

    /** The owner spoke of sleeping or of a time from now, so the answer may set the 30 minute timer. */
    fun maySleep(asked: String, before: String?): Boolean = words(asked).any { it in SLEEP_TALK } || saysYesTo(asked, before) { it in SLEEP_TALK }

    private fun saysYesTo(asked: String, before: String?, about: (String) -> Boolean): Boolean =
        before != null && CommandGuard.isYes(asked) && words(before).any(about)
}
