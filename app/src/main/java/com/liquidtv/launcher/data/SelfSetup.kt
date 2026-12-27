package com.liquidtv.launcher.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/** What the TV's "Pair device with pairing code" dialog shows. */
data class PairingInfo(val code: String, val host: String, val port: Int)

/** Reads the Wireless debugging screens' text (seen through LiquidTV's accessibility service). */
object PairingScreen {
    private val hostPort = Regex("""\b(\d{1,3}(?:\.\d{1,3}){3}):(\d{2,5})\b""")
    private val sixDigits = Regex("""(?<![\d.:])(\d{6})(?![\d.:])""")

    /** The pairing dialog: a six-digit code plus the pairing address. Null on any other screen. */
    fun parse(texts: List<String>): PairingInfo? {
        val all = texts.joinToString("\n")
        val addr = hostPort.find(all) ?: return null
        val withoutAddr = all.replace(addr.value, " ")
        val code = sixDigits.find(withoutAddr)?.groupValues?.get(1) ?: return null
        val port = addr.groupValues[2].toIntOrNull() ?: return null
        return PairingInfo(code, addr.groupValues[1], port)
    }

    /** The Wireless debugging main screen's "IP address & Port" (the address to connect to). */
    fun connectAddress(texts: List<String>): Pair<String, Int>? {
        val m = hostPort.find(texts.joinToString("\n")) ?: return null
        val port = m.groupValues[2].toIntOrNull() ?: return null
        return m.groupValues[1] to port
    }
}

/** The shell commands that give LiquidTV what a computer would otherwise give it over ADB. */
object SelfSetupCommands {
    fun grants(pkg: String): List<String> = listOf(
        "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
        "appops set $pkg SYSTEM_ALERT_WINDOW allow",
        "appops set $pkg WRITE_SETTINGS allow",
        "cmd notification allow_listener $pkg/$pkg.MediaWatchService"
    )

    /** Turns Wireless debugging off again once setup is done (sent last: it drops the connection). */
    const val WIRELESS_DEBUGGING_OFF = "settings put global adb_wifi_enabled 0"
}

/** ADB client key kept in LiquidTV's private files, so pairing is needed only once per TV. */
private class LiquidAdbManager(context: Context) : AbsAdbConnectionManager() {
    private val dir = File(context.filesDir, "adbkey").apply { mkdirs() }
    private val keyFile = File(dir, "key.pk8")
    private val certFile = File(dir, "cert.der")
    private val privateKey: PrivateKey
    private val certificate: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        var key: PrivateKey? = null
        var cert: Certificate? = null
        try {
            if (keyFile.exists() && certFile.exists()) {
                key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                cert = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream())
            }
        } catch (_: Exception) {
            key = null
            cert = null
        }
        if (key == null || cert == null) {
            val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            val kp = kpg.generateKeyPair()
            val name = X500Name("CN=LiquidTV")
            val now = System.currentTimeMillis()
            val holder = JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 3650L * 86_400_000L), name, kp.public
            ).build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
            cert = JcaX509CertificateConverter().getCertificate(holder)
            key = kp.private
            keyFile.writeBytes(key.encoded)
            certFile.writeBytes(cert.encoded)
        }
        privateKey = key!!
        certificate = cert!!
    }

    override fun getPrivateKey(): PrivateKey = privateKey
    override fun getCertificate(): Certificate = certificate
    override fun getDeviceName(): String = "LiquidTV"
}

/**
 * Gives LiquidTV the permissions a computer normally grants, using the TV's own Wireless debugging:
 * while the owner has the "Pair device with pairing code" dialog open, the accessibility service reads
 * the code, LiquidTV pairs with its own TV, runs [SelfSetupCommands.grants] and switches Wireless
 * debugging off again. The screen is only read while a setup the owner started is waiting.
 */
object SelfSetup {
    enum class Step { IDLE, WAITING_FOR_CODE, PAIRING, CONNECTING, GRANTING, DONE, FAILED }

    private const val TAG = "LiquidTV_Setup"
    private const val WAIT_MS = 10 * 60_000L

    @Volatile var step: Step = Step.IDLE
        private set
    @Volatile var message: String = ""
        private set
    @Volatile private var deadline = 0L
    @Volatile private var pairingPort = -1
    @Volatile private var connectHint: Pair<String, Int>? = null
    /** A code that already failed: not tried again while it stays on screen. */
    @Volatile private var failedPairing: PairingInfo? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }

    private fun set(s: Step, msg: String) {
        step = s
        message = msg
        Log.i(TAG, "$s: $msg")
        synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }
    }

    fun hasFullControl(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Wireless debugging (pairing codes) exists from Android 11. */
    fun canSelfSetup(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun isWaiting(): Boolean =
        (step == Step.WAITING_FOR_CODE || step == Step.CONNECTING) && System.currentTimeMillis() < deadline

    /** The owner pressed Start: from now on (10 min) the Wireless debugging screens are read. */
    fun start(context: Context) {
        if (hasFullControl(context)) {
            set(Step.DONE, "Full control is already on.")
            return
        }
        deadline = System.currentTimeMillis() + WAIT_MS
        pairingPort = -1
        connectHint = null
        failedPairing = null
        set(Step.WAITING_FOR_CODE, "Waiting for the pairing code…")
    }

    /** The pairing under way. */
    @Volatile private var work: kotlinx.coroutines.Job? = null

    fun cancel() {
        // Left the setup: no permission may be taken after that.
        work?.cancel()
        work = null
        deadline = 0L
        if (step != Step.DONE) set(Step.IDLE, "")
    }

    /** Called by the accessibility service with the text on a Settings screen. */
    fun onScreenText(context: Context, texts: List<String>) {
        if (!isWaiting()) return
        val app = context.applicationContext
        when (step) {
            Step.WAITING_FOR_CODE -> {
                val info = PairingScreen.parse(texts) ?: return
                if (info == failedPairing) return
                pairingPort = info.port
                set(Step.PAIRING, "Pairing with this TV…")
                work = scope.launch { pairThenGrant(app, info) }
            }
            Step.CONNECTING -> {
                val addr = PairingScreen.connectAddress(texts) ?: return
                if (addr.second != pairingPort) connectHint = addr
            }
            else -> Unit
        }
    }

    private suspend fun pairThenGrant(context: Context, info: PairingInfo) {
        val adb = try {
            LiquidAdbManager(context)
        } catch (e: Exception) {
            return set(Step.FAILED, "Could not make a pairing key (${e.javaClass.simpleName}).")
        }
        val paired = listOf("127.0.0.1", info.host).distinct().any { host ->
            try {
                adb.pair(host, info.port, info.code)
            } catch (e: Exception) {
                Log.w(TAG, "pair $host failed", e)
                false
            }
        }
        // The steps that talk to the TV can't be interrupted: look before each one that changes something.
        currentCoroutineContext().ensureActive()
        if (!paired) {
            failedPairing = info
            deadline = System.currentTimeMillis() + WAIT_MS
            return set(Step.WAITING_FOR_CODE, "Pairing failed. Open \"Pair device with pairing code\" again.")
        }
        set(Step.CONNECTING, "Paired. Connecting…")
        val connected = withTimeoutOrNull(45_000L) {
            while (true) {
                val ok = try {
                    adb.connectTls(context, 6_000L)
                } catch (e: Exception) {
                    Log.w(TAG, "connectTls", e); false
                }
                if (ok) return@withTimeoutOrNull true
                val hint = connectHint
                if (hint != null) {
                    val viaHint = listOf("127.0.0.1", hint.first).distinct().any { host ->
                        try {
                            adb.connect(host, hint.second)
                        } catch (e: Exception) {
                            Log.w(TAG, "connect $host:${hint.second}", e); false
                        }
                    }
                    if (viaHint) return@withTimeoutOrNull true
                }
                delay(1_500L)
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
        currentCoroutineContext().ensureActive()
        if (!connected) {
            return failAndReturn(context, "Paired, but could not connect. Keep Wireless debugging on and press Start again.")
        }
        set(Step.GRANTING, "Giving LiquidTV full control…")
        for (cmd in SelfSetupCommands.grants(context.packageName)) {
            currentCoroutineContext().ensureActive()
            val out = runShell(adb, cmd)
            Log.i(TAG, "$cmd -> ${out.trim()}")
        }
        delay(300L)
        if (!hasFullControl(context)) {
            runCatching { adb.disconnect() }
            return failAndReturn(context, "This TV refused the permission. Use a computer (see the README).")
        }
        runCatching { com.liquidtv.launcher.RemoteButtonService.ensureEnabled(context) }
        runCatching { com.liquidtv.launcher.MediaWatchService.ensureEnabled(context) }
        runShell(adb, SelfSetupCommands.WIRELESS_DEBUGGING_OFF)
        runCatching { adb.disconnect() }
        runCatching {
            if (Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) != 0) {
                Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 0)
            }
        }
        deadline = 0L
        set(Step.DONE, "Done. Full control is on, and Wireless debugging is off again.")
        bringSetupBack(context)
    }

    /** Back from the Settings app to LiquidTV's Setup screen once a step finishes or fails. */
    private fun bringSetupBack(context: Context) {
        try {
            context.startActivity(
                android.content.Intent(context, com.liquidtv.launcher.SetupActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (_: Exception) {
        }
    }

    private fun failAndReturn(context: Context, msg: String) {
        deadline = 0L
        set(Step.FAILED, msg)
        bringSetupBack(context)
    }

    private fun runShell(adb: AbsAdbConnectionManager, cmd: String): String = try {
        adb.openStream("shell:$cmd").use { stream ->
            stream.openInputStream().bufferedReader().readText()
        }
    } catch (e: Exception) {
        "error: ${e.message}"
    }
}
