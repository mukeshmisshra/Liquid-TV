package com.liquidtv.launcher.data

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TrackedSubscription(
    val id: String,
    val displayName: String,
    val packageName: String,
    val aliases: List<String>
)

data class SubscriptionStatus(
    val service: TrackedSubscription,
    val expiryMs: Long?,
    val daysRemaining: Int?,
    val formattedDate: String?,
    val shortBadge: String,
    val accentColor: Int
)

/**
 * Tracks OTT subscription expiry dates (Netflix, JioHotstar, Prime Video, SonyLIV)
 * locally with TV D-pad presets, app-card countdown badges, and Hindi/English voice control.
 */
object SubscriptionTracker {

    private const val COLOR_GREEN = 0xD910B981.toInt()
    private const val COLOR_AMBER = 0xE6F59E0B.toInt()
    private const val COLOR_ROSE = 0xE6E11D48.toInt()
    private const val COLOR_MUTED = 0x99334155.toInt()

    val SERVICES = listOf(
        TrackedSubscription(
            id = "netflix",
            displayName = "Netflix",
            packageName = "com.netflix.ninja",
            aliases = listOf("netflix", "नेटफ्लिक्स")
        ),
        TrackedSubscription(
            id = "hotstar",
            displayName = "JioHotstar",
            packageName = "in.startv.hotstar",
            aliases = listOf("hotstar", "jiohotstar", "jio hotstar", "हॉटस्टार", "जियोहॉटस्टार")
        ),
        TrackedSubscription(
            id = "prime",
            displayName = "Prime Video",
            packageName = "com.amazon.amazonvideo.livingroom",
            aliases = listOf("prime video", "prime", "amazon prime", "amazon", "प्राइम वीडियो", "प्राइम")
        ),
        TrackedSubscription(
            id = "sonyliv",
            displayName = "SonyLIV",
            packageName = "com.sonyliv",
            aliases = listOf("sonyliv", "sony liv", "sony", "सोनी", "सोनीलिव")
        )
    )

    fun serviceForPackage(pkg: String): TrackedSubscription? =
        SERVICES.firstOrNull { it.packageName == pkg }

    fun serviceForApp(pkg: String, label: String): TrackedSubscription {
        serviceForPackage(pkg)?.let { return it }
        return TrackedSubscription(
            id = "pkg:$pkg",
            displayName = label.ifBlank { pkg },
            packageName = pkg,
            aliases = listOf(label.lowercase(Locale.ROOT), pkg.lowercase(Locale.ROOT))
        )
    }

    fun getAllStatuses(prefs: PrefsManager, installedApps: List<AppEntry> = emptyList()): List<SubscriptionStatus> {
        val map = prefs.getSubscriptionExpiries()
        val core = SERVICES.map { svc -> statusFromExpiry(svc, map[svc.id]) }
        if (installedApps.isEmpty()) return core
        val corePkgs = SERVICES.map { it.packageName }.toSet()
        val extraApps = installedApps
            .filter { it.packageName !in corePkgs && (it.isFavorite || it.category == AppCategory.STREAMING || map.containsKey("pkg:${it.packageName}")) }
            .map { app ->
                val svc = serviceForApp(app.packageName, app.label)
                statusFromExpiry(svc, map[svc.id])
            }
        return core + extraApps
    }

    fun getStatus(prefs: PrefsManager, service: TrackedSubscription): SubscriptionStatus {
        val exp = prefs.getSubscriptionExpiries()[service.id]
        return statusFromExpiry(service, exp)
    }

    /** Badge text for a streaming app with no plan entered yet. */
    const val SET_PLAN_BADGE = "⏳ Set Plan"

    fun getBadgeForApp(prefs: PrefsManager?, app: AppEntry): Pair<String, Int>? {
        if (prefs == null) return null
        val svc = serviceForApp(app.packageName, app.label)
        val st = getStatus(prefs, svc)
        if (st.expiryMs != null) {
            return st.shortBadge to st.accentColor
        }
        val isStreaming = app.category == AppCategory.STREAMING || serviceForPackage(app.packageName) != null
        return if (isStreaming) (SET_PLAN_BADGE to 0xB30F172A.toInt()) else null
    }

    fun setDaysRemaining(prefs: PrefsManager, serviceId: String, days: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, days.coerceAtLeast(0))
        }
        prefs.setSubscriptionExpiry(serviceId, cal.timeInMillis)
    }

    fun setExactExpiryDate(prefs: PrefsManager, serviceId: String, year: Int, monthZeroBased: Int, day: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        prefs.setSubscriptionExpiry(serviceId, cal.timeInMillis)
    }

    fun clearSubscription(prefs: PrefsManager, serviceId: String) {
        prefs.setSubscriptionExpiry(serviceId, null)
    }

    fun summaryPillText(prefs: PrefsManager): String {
        val map = prefs.getSubscriptionExpiries()
        val tracked = map.keys.mapNotNull { id ->
            val svc = SERVICES.firstOrNull { it.id == id }
                ?: if (id.startsWith("pkg:")) TrackedSubscription(id, id.removePrefix("pkg:").substringAfterLast('.').replaceFirstChar { it.uppercase() }, id.removePrefix("pkg:"), emptyList()) else null
            svc?.let { statusFromExpiry(it, map[id]) }
        }
        if (tracked.isEmpty()) {
            return "🎟 Subscriptions  •  Track All Apps"
        }
        val parts = tracked.sortedBy { it.daysRemaining ?: Int.MAX_VALUE }.take(4).map { st ->
            val shortName = when (st.service.id) {
                "hotstar" -> "Hotstar"
                "prime" -> "Prime"
                "sonyliv" -> "Sony"
                else -> st.service.displayName
            }
            val d = st.daysRemaining ?: 0
            if (d <= 0) "$shortName Expired" else "$shortName ${d}d"
        }
        return "🎟 ${parts.joinToString(" • ")}"
    }

    fun expiringSoonAlert(prefs: PrefsManager): String? {
        val soon = getAllStatuses(prefs).filter { (it.daysRemaining ?: 999) <= 5 }
        if (soon.isEmpty()) return null
        return soon.joinToString(", ") { st ->
            val d = st.daysRemaining ?: 0
            if (d <= 0) "${st.service.displayName} expired" else "${st.service.displayName} ${d}d left"
        }
    }

    /**
     * Handles voice/typed queries for viewing or setting OTT subscription expiries.
     * Returns Pair(spokenAnswer, openSheet) or null if unrelated.
     */
    fun handleVoiceCommand(prefs: PrefsManager, rawQuery: String): Pair<String, Boolean>? {
        // "prime minister" is not Prime Video.
        val q = rawQuery.lowercase(Locale.ROOT).replace("prime minister", "pm")
        // Latin words must match whole words: "today" is not "day", "planet" is not "plan".
        fun has(w: String) = if (w.any { it in 'a'..'z' }) Regex("(?<![a-z])${Regex.escape(w)}(?![a-z])").containsMatchIn(q) else q.contains(w)
        val matchedService = SERVICES.firstOrNull { svc -> svc.aliases.any { has(it) } }
        val mentionsSub = has("subscription") || has("subs") || has("plan") ||
            has("expiry") || has("expire") || has("renew") || has("validity") || has("recharge") ||
            q.contains("kitne din") || q.contains("kitna din") || q.contains("kab khatam") ||
            q.contains("सब्सक्रिप्शन") || q.contains("रिन्यू") || q.contains("प्लान") || q.contains("कितने दिन") || q.contains("कब खत्म")

        val explicitSubWords = has("subscription") || has("subscriptions") || has("subs") || has("ott") || q.contains("सब्सक्रिप्शन")
        // Another request that just names a service with a date or a number of days: a release date
        // ("Netflix pe 20 December ko kya aa raha hai"), a title ("Netflix pe 365 Days chalao") or a
        // delivery ("Amazon order 2 din mein aayega?"). These used to overwrite the saved expiry.
        val otherIntent = q.contains("?") || has("kya") || has("kaun") || has("kaunsi") || has("kaunsa") ||
            has("what") || has("which") || has("when") || has("kab") ||
            has("chalao") || has("chala") || has("lagao") || has("play") || has("dikhao") || has("dekhna") || has("watch") ||
            has("release") || has("aayega") || has("aayegi") || has("aaega") || has("aaegi") ||
            q.contains("aa raha") || q.contains("aa rahi") || has("order") || has("delivery") || has("deliver") ||
            has("match") || has("episode") || has("season") || has("movie") || has("film") || has("series") ||
            has("trailer") || has("show") ||
            q.contains("क्या") || q.contains("कब") || q.contains("चलाओ") || q.contains("रिलीज")
        if (otherIntent && !mentionsSub && !explicitSubWords) return null

        // Check exact calendar date first (e.g. "30 October 2027", "15 Jan 2027", "30 अक्टूबर 2027")
        val exactDate = parseExactDateFromQuery(q)
        if (matchedService != null && exactDate != null) {
            setExactExpiryDate(prefs, matchedService.id, exactDate.first, exactDate.second, exactDate.third)
            val st = getStatus(prefs, matchedService)
            val dLeft = st.daysRemaining ?: 0
            return "${matchedService.displayName} की रिन्यूअल डेट ${st.formattedDate} सेव कर दी है—अब यह $dLeft दिन और चलेगा।" to false
        }

        // Generic words (plan, renew, recharge, kitne din...) only mean an OTT plan when a service is
        // named: "best plan for weight loss" or "renew passport" are questions for Gemini.
        val explicitSub = has("subscription") || has("subscriptions") || has("subs") || has("ott") || q.contains("सब्सक्रिप्शन")
        val timeWords = has("din") || has("day") || has("days") || has("month") || has("months") || has("year") || has("khatam") ||
            q.contains("दिन") || q.contains("महीना") || q.contains("साल")
        if (!explicitSub && !(matchedService != null && (mentionsSub || timeWords))) {
            return null
        }

        // Check if user wants to CLEAR a service
        if (matchedService != null && (q.contains("clear") || q.contains("remove") || q.contains("delete") || q.contains("हटा"))) {
            clearSubscription(prefs, matchedService.id)
            return "${matchedService.displayName} का सब्सक्रिप्शन रिमाइंडर हटा दिया है।" to false
        }

        // Check if user is SETTING a duration (e.g. "Netflix 30 din ka hai", "Hotstar 3 months", "Prime 1 year")
        val numMatch = Regex("""(\d+)\s*(days?|din|d\b|दिन|months?|mahine|mahina|महीना|महीने|years?|saal|yr|साल)""").find(q)
        if (matchedService != null && numMatch != null) {
            val count = numMatch.groupValues[1].toIntOrNull()?.coerceIn(1, 1825)
            val unit = numMatch.groupValues[2]
            if (count != null) {
                val days = when {
                    unit.startsWith("m") || unit.contains("मही") -> count * 30
                    unit.startsWith("y") || unit.startsWith("s") || unit.contains("साल") -> count * 365
                    else -> count
                }
                setDaysRemaining(prefs, matchedService.id, days)
                val st = getStatus(prefs, matchedService)
                return "${matchedService.displayName} का प्लान $days दिनों के लिए सेव कर दिया है, यह ${st.formattedDate} तक चलेगा।" to false
            }
        }

        // Otherwise REPORT status for matched service or all 4 OTTs
        val targets = if (matchedService != null) listOf(getStatus(prefs, matchedService)) else getAllStatuses(prefs)
        val setItems = targets.filter { it.expiryMs != null }
        if (setItems.isEmpty()) {
            val names = targets.joinToString(", ") { it.service.displayName }
            return "अभी $names की एक्सपायरी डेट सेट नहीं है। मैं सब्सक्रिप्शन पेज खोल रहा हूँ—या सीधे बोलें 'Netflix 30 दिन का है'।" to true
        }

        val lines = targets.joinToString("। ") { st ->
            when {
                st.expiryMs == null -> "${st.service.displayName} सेट नहीं है"
                (st.daysRemaining ?: 0) <= 0 -> "${st.service.displayName} की वैलिडिटी ${st.formattedDate} को खत्म हो चुकी है"
                st.daysRemaining == 1 -> "${st.service.displayName} कल यानी ${st.formattedDate} तक चलेगा (1 दिन बाकी)"
                else -> "${st.service.displayName} अभी ${st.daysRemaining} दिन और चलेगा (${st.formattedDate} तक)"
            }
        }
        return "$lines।" to (matchedService == null)
    }

    private fun parseExactDateFromQuery(q: String): Triple<Int, Int, Int>? {
        val monthAliases = listOf(
            Calendar.JANUARY to listOf("january", "jan", "जनवरी"),
            Calendar.FEBRUARY to listOf("february", "feb", "फ़रवरी", "फरवरी"),
            Calendar.MARCH to listOf("march", "mar", "मार्च"),
            Calendar.APRIL to listOf("april", "apr", "अप्रैल"),
            Calendar.MAY to listOf("may", "मई"),
            Calendar.JUNE to listOf("june", "jun", "जून"),
            Calendar.JULY to listOf("july", "jul", "जुलाई"),
            Calendar.AUGUST to listOf("august", "aug", "अगस्त"),
            Calendar.SEPTEMBER to listOf("september", "sept", "sep", "सितंबर", "सितम्बर"),
            Calendar.OCTOBER to listOf("october", "oct", "अक्टूबर", "अक्तूबर"),
            Calendar.NOVEMBER to listOf("november", "nov", "नवंबर", "नवम्बर"),
            Calendar.DECEMBER to listOf("december", "dec", "दिसंबर", "दिसम्बर")
        )
        val allNames = monthAliases.flatMap { it.second }.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        // Whole month names only: "3 marvel" is not 3 March, "365 days" is not a date.
        val dayFirst = Regex("""(?<!\d)(\d{1,2})\s*(?:st|nd|rd|th)?\s*($allNames)(?![a-z])(?:\s*,?\s*(20\d{2}))?""").find(q)
        val monthFirst = Regex("""(?<![a-z])($allNames)\s+(\d{1,2})(?!\d)(?:st|nd|rd|th)?(?:\s*,?\s*(20\d{2}))?""").find(q)
        val day: Int
        val monthToken: String
        val yearStr: String?
        if (dayFirst != null) {
            day = dayFirst.groupValues[1].toIntOrNull() ?: return null
            monthToken = dayFirst.groupValues[2]
            yearStr = dayFirst.groupValues[3].takeIf { it.isNotBlank() }
        } else if (monthFirst != null) {
            monthToken = monthFirst.groupValues[1]
            day = monthFirst.groupValues[2].toIntOrNull() ?: return null
            yearStr = monthFirst.groupValues[3].takeIf { it.isNotBlank() }
        } else {
            return null
        }
        val monthIdx = monthAliases.firstOrNull { (_, names) -> monthToken in names }?.first ?: return null
        if (day !in 1..31) return null
        val now = Calendar.getInstance()
        val year = yearStr?.toIntOrNull() ?: run {
            val curY = now.get(Calendar.YEAR)
            val test = Calendar.getInstance().apply { set(curY, monthIdx, day, 23, 59, 0) }
            if (test.timeInMillis < now.timeInMillis) curY + 1 else curY
        }
        return Triple(year, monthIdx, day)
    }

    private fun statusFromExpiry(svc: TrackedSubscription, expiryMs: Long?): SubscriptionStatus {
        if (expiryMs == null || expiryMs <= 0L) {
            return SubscriptionStatus(
                service = svc,
                expiryMs = null,
                daysRemaining = null,
                formattedDate = null,
                shortBadge = "Set Plan",
                accentColor = COLOR_MUTED
            )
        }
        val todayStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val diffDays = TimeUnit.MILLISECONDS.toDays(expiryMs - todayStart).toInt()
        val activeToday = diffDays == 0 && expiryMs > System.currentTimeMillis()
        val effectiveDays = if (activeToday) 1 else diffDays
        val fmt = SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(Date(expiryMs))
        val (badge, color) = when {
            effectiveDays <= 0 -> "Expired" to COLOR_ROSE
            activeToday -> "Ends today" to COLOR_AMBER
            effectiveDays == 1 -> "1d left" to COLOR_AMBER
            effectiveDays <= 7 -> "${effectiveDays}d left" to COLOR_AMBER
            else -> "${effectiveDays}d left" to COLOR_GREEN
        }
        return SubscriptionStatus(
            service = svc,
            expiryMs = expiryMs,
            daysRemaining = effectiveDays,
            formattedDate = fmt,
            shortBadge = badge,
            accentColor = color
        )
    }
}
