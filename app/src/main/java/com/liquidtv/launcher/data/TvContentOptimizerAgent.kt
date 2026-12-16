package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Second Autonomous AI Agent ('Friday'), the bug hunter: scans the TV for broken states each cycle,
 * thinks about causes with Gemini, applies safe fixes (BugHunter) and notes code bugs as todos.
 * Earlier role ('Curator'):
 * Shares full TV permissions, Accessibility controls, Wi-Fi/Settings access, and the shared
 * AgentNotebook with Agent 1 (TvGuardianAgent). Focuses on daily genre movies, Google TV Wallpapers,
 * artwork LRU cache balance, trailer pre-warming, and OTT expiry monitoring.
 */
object TvContentOptimizerAgent {

    private const val TAG = "LiquidTV_Agent2"

    suspend fun runPartnerCycle(
        context: Context,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        prefs: PrefsManager,
        guardianSummary: String,
        online: Boolean = true
    ): String = withContext(Dispatchers.IO) {
        val executed = mutableListOf<String>()
        val stillBroken = mutableListOf<String>()
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val availMb = mi.availMem / (1024L * 1024L)

            // 1. Bug hunt: scan the TV for known broken states.
            val scan = BugHunter.scan(context, prefs)
            // Jobs Jarvis handed over in his turn (always from Friday's own safe list).
            val fromJarvis = AgentTeam.takeJobs(context, "Friday")
            val snapshot = buildString {
                append("BUG SCAN:\n").append(scan.reportText())
                append("- Partner Agent 1 (Jarvis) just reported: $guardianSummary\n")
                AgentTeam.pendingProposal(context)?.let { (acts, why) ->
                    append("- Jarvis proposes risky actions (${why}): ${acts.joinToString(", ")}. Review each: [REVIEW: ACTION=ok | reason] or [REVIEW: ACTION=stop | reason]. Say stop if the owner may be watching, it would undo their choice, or the numbers do not need it.\n")
                }
                if (fromJarvis.isNotEmpty()) append("- Jarvis handed you: ${fromJarvis.joinToString("; ") { "${it.job} (${it.why})" }} — these run in this turn.\n")
                append("- Free RAM: ${availMb}MB (lowMemory=${mi.lowMemory}), Internet: $online\n")
            }

            // 2. Friday thinks (Gemini) about causes and picks fixes from the safe list.
            val apiKey = prefs.getGeminiApiKey()
            var chosenFixes = emptySet<String>()
            var fridaySummary: String? = null
            if (online && apiKey.isNotBlank() && scan.issues.isNotEmpty()) {
                val raw = catalog.planContentAgentActions(
                    apiKey,
                    snapshot,
                    AgentNotebook.formatForAiPrompt(context),
                    brainPromptText = AgentBrain.formatForAiPrompt(context) + "\n" + AgentTeam.promptFor(context, "Friday")
                )
                if (!raw.isNullOrBlank()) {
                    AgentTeam.markInboxRead(context, "Friday")
                    val afterNotes = AgentNotebook.applyAiDirectives(context, raw, agentIndex = 2, authorLabel = "Friday")
                    AgentTeam.recordReviews(context, TeamRules.parseReviews(afterNotes))
                    val afterLearning = AgentTeam.applyJobRequests(context,
                        AgentTeam.applyMessages(context, AgentBrain.applyAiLearning(context, afterNotes, "Friday"), "Friday"), "Friday")
                    val parsed = parseFixes(afterLearning)
                    chosenFixes = parsed.first.filter { it in BugHunter.FIXES }.toSet()
                    fridaySummary = AgentTeam.speakToUser(TeamRules.stripReviews(parsed.second)).ifBlank { null }
                }
            }

            // 3. Safe fixes always run for the bugs that have one, even offline or without a key;
            //    Friday's choices are added on top.
            val jarvisAsked = fromJarvis.map { it.job }.toSet()
            val fixes = (scan.issues.mapNotNull { it.autoFix }.filter { it != "MARK_CRASHES_REVIEWED" || fridaySummary != null } + chosenFixes + jarvisAsked).distinct()
            for (fix in fixes) {
                val line = BugHunter.applyFix(context, fix)
                if (line == null) {
                    if (fix in jarvisAsked) AgentTeam.recordJobResult(context, "Jarvis", fix, "not needed: Friday found it already fine")
                    continue
                }
                val worked = !line.contains("still down")
                AgentBrain.recordAction(context, "FRIDAY_$fix", worked)
                val shown = if (fix in jarvisAsked) "$line (Jarvis asked)" else line
                if (fix in jarvisAsked) AgentTeam.recordJobResult(context, "Jarvis", fix, if (worked) "done: $line" else "tried, did not work: $line")
                if (worked) executed.add(shown) else stillBroken.add("${scan.issues.firstOrNull { it.autoFix == fix }?.id ?: fix}: $line")
            }
            // Bugs in Jarvis's area go to him as jobs, with or without Gemini; he runs them right after.
            scan.issues.forEach { bug -> bug.partnerJob?.let { AgentTeam.requestJob(context, "Friday", "Jarvis", it, "${bug.id}: ${bug.text.take(90)}") } }
            // Bug todos whose bug is gone from this scan are done.
            val openIds = scan.issues.map { it.id }.toSet()
            AgentNotebook.readSnapshot(context).todoItems.map { it.text }.forEach { t ->
                val id = Regex("""^Bug(?: not fixed by Friday)? ([A-Z_]+):""").find(t)?.groupValues?.get(1)
                if (id != null && id !in openIds) AgentNotebook.completeTodo(context, t, author = "Friday")
            }
            // A fix that did not take: leave a todo so it is not reported as fixed.
            stillBroken.forEach { AgentNotebook.addTodo(context, "Bug not fixed by Friday $it — reboot TV or re-allow via adb") }
            // Bugs that need a code change still get a notebook todo without Gemini.
            if (fridaySummary == null) {
                val todos = AgentNotebook.readSnapshot(context).todoItems.map { it.text }
                scan.issues.filter { it.autoFix == null && it.partnerJob == null }.forEach { bug ->
                    if (todos.none { it.contains(bug.id) }) AgentNotebook.addTodo(context, "Bug ${bug.id}: ${bug.text.take(150)}")
                }
            }

            // 4. Routine content upkeep keeps running in the background (no longer Friday's focus),
            //    but not while the owner is watching something.
            val watching = TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank,
                (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true)
            if (online && !watching) {
                if (!AgentTeam.partnerDidRecently(context, "Friday", "RAM tuned", 10 * 60_000L) &&
                    (availMb < AgentBrain.policy(context, AgentBrain.Tunable.RAM_TRIM_THRESHOLD_MB) || mi.lowMemory)
                ) artworkLoader.trimForBackground()
                catalog.refreshLiveCatalog(context)
                if (AgentNotebook.isWebIntelStale(context, if (DataSaver.isMetered(context)) 8 * 3600_000L else 4 * 3600_000L)) {
                    if (catalog.researchLiveTrendingShowsAndMovies(context).isNotBlank()) DailyPicks.refreshIfNeeded(context, catalog, prefs, force = true)
                }
                GoogleWallpaperController.ensureSystemBackdropActive(context)
                GoogleWallpaperController.fetchGoogleWallpaper(context, advanceNext = false)
            }
            // Live TV: check a few channel streams while idle; dead ones move down the lists.
            if (ChannelHealth.shouldProbe(online, DataSaver.isMetered(context), watching)) {
                val deadBefore = ChannelHealth.deadUrls(context).size
                val list = LiveTvRepository.channels.ifEmpty { LiveTvRepository.load(context) }
                val checked = ChannelHealth.probeBatch(context, list)
                val deadNow = ChannelHealth.deadUrls(context).size
                Log.i(TAG, "Live TV check: $checked channels probed, $deadNow dead")
                if (deadNow > deadBefore) AgentNotebook.recordDone(context, "Live TV: $deadNow dead channels moved down", author = "Friday")
            }

            val stamp = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            val found = scan.issues.size
            val out = fridaySummary?.takeIf { it.isNotBlank() && stillBroken.isEmpty() }
                ?: if (found == 0) "Friday ($stamp): कोई bug नहीं मिला (${scan.healthy.size} चीज़ें जाँचीं)।"
                else "Friday ($stamp): $found bug मिले, ${executed.size} ठीक किए${if (executed.isNotEmpty()) " (${executed.joinToString(", ")})" else ""}${if (stillBroken.isNotEmpty()) ", ${stillBroken.size} ठीक नहीं हुए" else ""}।"
            AgentNotebook.setWorkingOn(context, "Bug hunt — $found found, ${executed.size} fixed", agentIndex = 2)
            AgentNotebook.recordDone(context, if (executed.isEmpty()) "Bug scan: $found found" else "Bug fixes: ${executed.take(3).joinToString(", ")}", author = "Friday")
            AgentTeam.recordTurn(context, "Friday", executed.ifEmpty { listOf("Bug scan clean") }, out)
            Log.i(TAG, "Friday bug hunt | issues=${scan.issues.map { it.id }} | fixes=$fixes | executed=$executed")
            out
        } catch (e: Exception) {
            Log.w(TAG, "Friday cycle warning: ${e.message}")
            "Friday check completed."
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
