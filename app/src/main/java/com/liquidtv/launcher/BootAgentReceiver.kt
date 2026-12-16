package com.liquidtv.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.liquidtv.launcher.data.TvGuardianAgent
import com.liquidtv.launcher.data.WifiAutoReconnectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Triggers the AI TV Guardian Agent and Wi-Fi Auto-Reconnect watchdog when the TV boots or updates.
 */
class BootAgentReceiver : BroadcastReceiver() {

    private companion object {
        /** Well under the 10s foreground-broadcast ANR limit. */
        const val BROADCAST_HOLD_MS = 4_000L
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appCtx = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                RemoteButtonService.ensureEnabled(appCtx)
                MediaWatchService.ensureEnabled(appCtx)
                WifiAutoReconnectManager.start(appCtx)
                // The agent cycle runs in the agent's own scope and can take longer than the
                // broadcast deadline. Holding the broadcast open for it caused an ANR on
                // MY_PACKAGE_REPLACED, so release the broadcast after a short wait and let the
                // cycle keep running in the background.
                val job = TvGuardianAgent.launchFromBootOrBroadcast(appCtx)
                withTimeoutOrNull(BROADCAST_HOLD_MS) { job.join() }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}
