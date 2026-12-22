package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * Second autonomous agent ('Friday'), the bug hunter: scans the TV for broken states each cycle,
 * applies safe fixes (BugHunter), checks that they held, and keeps a case file of what comes back
 * (BugLedger). She asks Gemini about causes only when the bugs are ones she hasn't thought about
 * lately. While the TV is idle she also keeps trending shows, today's picks and the wallpaper fresh.
 */
object TvContentOptimizerAgent {

    private const val TAG = "LiquidTV_Agent2"
    private const val WALLPAPER_MAX_AGE_MS = 12 * 3600_000L

    suspend fun runPartnerCycle(
        context: Context,
        catalog: CatalogRepository,
        prefs: PrefsManager,
        guardianSummary: String,
        online: Boolean = true,
        ownerAsked: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val executed = mutableListOf<String>()
        val stillBroken = mutableListOf<String>()
        val executedBugs = mutableSetOf<String>()
        val waiting = mutableSetOf<String>()
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val now = System.currentTimeMillis()

            // 1. Bug hunt: scan the TV for known broken states and file them.
            val scan = BugHunter.scan(context, prefs)
            val openIds = scan.issues.map { it.id }.toSet()
            val fresh = BugLedger.observe(context, openIds, BugHunter.currentCause(context), now)
            scan.issues.filter { it.id in fresh }.forEach { bug ->
                BugLedger.case(context, bug.id).lesson(now, bug.autoFix)?.let { AgentBrain.learn(context, it, "Friday") }
            }
            // Jobs Jarvis handed over in his turn (always from Friday's own safe list).
            val fromJarvis = AgentTeam.takeJobs(context, "Friday")
            val proposal = AgentTeam.pendingProposal(context)
            val snapshot = buildString {
                append("BUG SCAN:\n").append(scan.reportText())
                scan.issues.forEach { bug ->
                    BugLedger.case(context, bug.id).describe(now).takeIf { it.isNotBlank() }?.let { append("- CASE HISTORY ${bug.id}: $it\n") }
                }
                append("- Partner Agent 1 (Jarvis) just reported: $guardianSummary\n")
                proposal?.let { (acts, why) ->
                    append("- Jarvis proposes risky actions (${why}): ${acts.joinToString(", ")}. Review each: [REVIEW: ACTION=ok | reason] or [REVIEW: ACTION=stop | reason]. Say stop if the owner may be watching, it would undo their choice, or the numbers do not need it.\n")
                }
                if (fromJarvis.isNotEmpty()) append("- Jarvis handed you: ${fromJarvis.joinToString("; ") { "${it.job} (${it.why})" }} — these run in this turn.\n")
                append("- Free RAM: ${mi.availMem / (1024L * 1024L)}MB (lowMemory=${mi.lowMemory}), Internet: $online\n")
            }

            // 2. Friday thinks (Gemini) about causes and picks fixes from the safe list, when there is
            //    something new to think about. Closing idle apps has its own rule; Jarvis's other
            //    risky ideas used to go unreviewed whenever the scan was clean.
            val needsReview = proposal?.first.orEmpty().any { it != "KILL_BACKGROUND_APPS" }
            val apiKey = prefs.getGeminiApiKey()
            // A bug her own fix cures is no reason to ask, unless it keeps failing or coming back.
            val puzzling = scan.issues.filter { bug ->
                val case = BugLedger.case(context, bug.id)
                ownerAsked || bug.autoFix == null || bug.id == "APP_CRASH" || case.failedFixes > 0 || case.recent(now).size >= BugLedger.REPEATS
            }.map { it.id }
            val state = (puzzling.sorted() + listOfNotNull("review".takeIf { needsReview })).joinToString("+")
            var chosenFixes = emptySet<String>()
            var fridaySummary: String? = null
            if (online && apiKey.isNotBlank() && state.isNotBlank() &&
                AgentBrain.shouldAskGemini(context, "Friday", state, ownerAsked, reflectionDue = false, metered = DataSaver.isMetered(context))
            ) {
                val raw = catalog.planContentAgentActions(
                    apiKey,
                    snapshot,
                    AgentNotebook.formatForAiPrompt(context),
                    brainPromptText = AgentBrain.formatForAiPrompt(context) + "\n" + AgentTeam.promptFor(context, "Friday")
                )
                AgentBrain.recordGeminiCall(context, "Friday", state, answered = !raw.isNullOrBlank())
                if (!raw.isNullOrBlank()) {
                    AgentTeam.markInboxRead(context, "Friday")
                    val afterNotes = AgentNotebook.applyAiDirectives(context, raw, agentIndex = 2, authorLabel = "Friday")
                    AgentTeam.recordReviews(context, TeamRules.parseReviews(afterNotes))
                    Normal.think(context, Normal.parseCauses(afterNotes))
                    val afterLearning = AgentTeam.applyJobRequests(context,
                        AgentTeam.applyMessages(context, AgentBrain.applyAiLearning(context, Normal.stripCauses(afterNotes), "Friday"), "Friday"), "Friday")
                    val parsed = parseFixes(afterLearning)
                    chosenFixes = parsed.first.filter { it in BugHunter.FIXES }.toSet()
                    fridaySummary = AgentTeam.speakToUser(TeamRules.stripReviews(parsed.second)).ifBlank { null }
                }
            }

            // 3. Notes first, so a crash is written down before it is marked as seen. A bug handed to
            //    Jarvis is noted only when it outlived his attempt.
            scan.issues.filter { bug ->
                bug.id == "APP_CRASH" || (bug.autoFix == null && (bug.partnerJob == null || bug.id !in fresh || bug.id == "STORAGE_FILLING"))
            }.forEach { bug ->
                val current = bug.id == "STORAGE_FILLING" || bug.id == "APP_TROUBLE" || bug.id.startsWith("UNUSUAL_")
                AgentNotebook.addTodo(context, "Bug ${bug.id}: ${bug.text.take(if (current) 230 else 150)}", refresh = current)
            }

            // 4. Safe fixes always run for the bugs that have one, even offline or without a key;
            //    Friday's choices are added on top. One that keeps failing is tried less and less often.
            val jarvisAsked = fromJarvis.map { it.job }.toSet()
            for (fix in (scan.issues.mapNotNull { it.autoFix } + chosenFixes + jarvisAsked).distinct()) {
                val bugId = scan.issues.firstOrNull { it.autoFix == fix }?.id
                if (bugId != null && !ownerAsked && !BugLedger.mayTry(context, bugId, now)) {
                    waiting += bugId
                    if (fix in jarvisAsked) AgentTeam.recordJobResult(context, "Jarvis", fix, "waiting: it failed lately, Friday tries again later")
                    continue
                }
                val line = BugHunter.applyFix(context, fix)
                if (line == null) {
                    if (fix in jarvisAsked) AgentTeam.recordJobResult(context, "Jarvis", fix, "not needed: Friday found it already fine")
                    continue
                }
                val worked = !line.contains("still down")
                AgentBrain.recordAction(context, "FRIDAY_$fix", worked)
                if (bugId != null) BugLedger.recordFix(context, bugId, worked)
                if (worked && bugId != null) executedBugs += bugId
                val shown = if (fix in jarvisAsked) "$line (Jarvis asked)" else line
                if (fix in jarvisAsked) AgentTeam.recordJobResult(context, "Jarvis", fix, if (worked) "done: $line" else "tried, did not work: $line")
                if (worked && bugId != "APP_CRASH") TrustRecord.add(context, TrustRecord.What.FIXED)
                if (worked) executed.add(shown) else stillBroken.add("${bugId ?: fix}: $line")
            }
            // Bugs in Jarvis's area go to him as jobs, with or without Gemini; he runs them right after.
            val watchingNow = TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank,
                (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true)
            scan.issues.forEach { bug ->
                val job = bug.partnerJob ?: return@forEach
                val odd = Normal.Measure.values().firstOrNull { it.bugId == bug.id }
                // An experiment counts only when it really runs, and heavy work waits while something plays.
                if (odd != null && watchingNow && job in TeamRules.HEAVY) return@forEach
                AgentTeam.requestJob(context, "Friday", "Jarvis", job, "${bug.id}: ${bug.text.take(90)}")
                if (odd != null) Normal.tried(context, odd, job, now)
            }
            // Bug notes whose bug is gone from this scan are done.
            val updatedAt = try { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime } catch (_: Exception) { 0L }
            AgentNotebook.readSnapshot(context).todoItems.forEach { t ->
                val id = BugLedger.idIn(t.text) ?: return@forEach
                if (id !in openIds && BugHunter.isNoteFinished(id, AgentNotebook.writtenAt(t), updatedAt, now)) AgentNotebook.completeTodo(context, t.text, author = "Friday")
            }
            // A fix that did not take: leave a note so it is not reported as fixed.
            stillBroken.forEach { AgentNotebook.addTodo(context, "Bug not fixed by Friday $it — reboot TV or re-allow via adb") }

            // What is still open and matters to the owner is said on screen, once, when nothing is playing.
            for (bug in scan.issues) {
                if (BugLedger.isMuted(context, bug.id) || bug.id in executedBugs || bug.id in fresh && bug.partnerJob != null) continue
                OwnerReport.notice("Bug ${bug.id}: ${bug.text}")?.let {
                    com.liquidtv.launcher.Notices.tell(context, "bug:${bug.id}", it, com.liquidtv.launcher.Notices.Level.SOON, showMs = 12_000L)
                }
            }

            // 5. Fresh shows, picks and wallpaper, never while the owner is watching something.
            val screenOn = (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true
            val watching = TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank, screenOn)
            if (online && !watching) {
                catalog.refreshLiveCatalog(context)
                val age = now - AgentNotebook.readSnapshot(context).webIntelAtMs
                val slowNow = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) in NetHealth.slowHours(AgentBrain.netSamples(context))
                val beforeStart = AgentBrain.habits(context).isBeforeUsualStart(Habits.hourNumber(now))
                if (TeamRules.contentRefreshDue(age, DataSaver.isMetered(context), beforeStart, slowNow)) {
                    if (catalog.researchLiveTrendingShowsAndMovies(context).isNotBlank()) DailyPicks.refreshIfNeeded(context, catalog, prefs, force = true)
                }
                GoogleWallpaperController.ensureSystemBackdropActive(context)
                GoogleWallpaperController.renewSavedWallpaper(context, WALLPAPER_MAX_AGE_MS)
            }
            // Live TV channels are not checked in the background: the owner asked for that to stay off.

            val found = scan.issues.size
            val open = scan.issues.filter { bug -> bug.autoFix == null || bug.id in waiting || stillBroken.any { it.startsWith("${bug.id}:") } }
                .mapNotNull { AgentTeam.GLOSSARY[it.id] }.distinct()
            val out = fridaySummary?.takeIf { stillBroken.isEmpty() }
                ?: if (found == 0) "Friday ने ${scan.healthy.size} चीज़ें जाँचीं, कोई गड़बड़ी नहीं मिली।"
                else "Friday को $found गड़बड़ी मिली, ${executed.size} ठीक की।" + if (open.isEmpty()) "" else " अभी बाकी: ${open.take(2).joinToString(", ")}।"
            AgentNotebook.setWorkingOn(context, "Bug hunt — $found found, ${executed.size} fixed", agentIndex = 2)
            // A clean scan is not news: noting each one pushed the real fixes out of the notebook.
            if (executed.isNotEmpty()) AgentNotebook.recordDone(context, "Bug fixes: ${executed.take(3).joinToString(", ")}", author = "Friday")
            AgentTeam.recordTurn(context, "Friday", executed.ifEmpty { listOf(if (found == 0) "Bug scan clean" else "Bug scan, $found open") }, out)
            Log.i(TAG, "Friday bug hunt | issues=$openIds new=$fresh | executed=$executed | failed=$stillBroken | waiting=$waiting")
            out
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Friday cycle warning: ${e.message}")
            "Friday की जाँच पूरी नहीं हो पाई।"
        }
    }

    private fun parseFixes(rawText: String): Pair<Set<String>, String> {
        val tagRegex = Regex("""\[(?:BUG_FIXES|CURATOR_ACTIONS):\s*([^\]]+)\]""", RegexOption.IGNORE_CASE)
        val match = tagRegex.find(rawText)
        val actions = match?.groupValues?.getOrNull(1)
            ?.split(",")
            ?.map { it.trim().uppercase(Locale.US) }
            ?.filter { it.isNotBlank() && it != "NONE" }
            ?.toSet()
            ?: emptySet()
        val cleanText = rawText.replace(tagRegex, "").trim()
        return actions to cleanText
    }
}
