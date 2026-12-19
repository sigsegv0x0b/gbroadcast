package app.homebroadcast.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.homebroadcast.data.Speaker
import java.util.ArrayDeque

/**
 * Discovers Google Cast devices on the LAN via mDNS (NSD) for `_googlecast._tcp`.
 *
 * mDNS over Wi-Fi is lossy and NSD's single query pass backs off quickly, so
 * discovery runs in rounds: every round stops/restarts NSD to send fresh queries,
 * resolves services one at a time (NsdManager allows only one resolve at once), and
 * retries failed resolves with backoff. Rounds repeat every few seconds, which
 * picks up speakers whose earlier replies were lost or arrived late.
 *
 * The speaker list is kept while a round is in progress (no flicker on refresh);
 * a speaker is dropped only after NSD reports it lost, or after it has been missing
 * for two consecutive rounds. Discovery is also restarted automatically whenever the
 * network changes (e.g. Wi-Fi connects or reconnects).
 */
class SpeakerDiscovery(context: Context, private val onChanged: (List<Speaker>) -> Unit) {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(NsdManager::class.java)
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private val cm = appContext.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private val speakers = LinkedHashMap<String, Speaker>() // key: serviceName
    private val activeServices = HashSet<String>()
    private val resolvingOrQueued = HashSet<String>()
    private val pendingInfos = HashMap<String, NsdServiceInfo>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private val resolveAttempts = HashMap<String, Int>()
    private val roundSeen = HashSet<String>()
    private val missedRounds = HashMap<String, Int>()

    private var resolving = false
    private var userStarted = false
    private var currentListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var roundGeneration = 0
    private var roundStartMs = 0L
    private var roundFinished = false
    private var finishCheckScheduled = false

    private val networkWatcher = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post { onNetworkAvailable() }
        }
    }

    fun start() {
        main.post {
            if (userStarted) return@post
            userStarted = true
            registerNetworkWatcher()
            beginRound(startDelayMs = 0)
        }
    }

    /** User-initiated refresh: starts a fresh query round but keeps the current list visible. */
    fun restart() {
        main.post {
            if (!userStarted) {
                userStarted = true
                registerNetworkWatcher()
            }
            beginRound(startDelayMs = 350)
        }
    }

    fun stop() {
        main.post {
            userStarted = false
            unregisterNetworkWatcher()
            cancelRound()
            releaseLock()
            if (speakers.isNotEmpty()) {
                speakers.clear()
                onChanged(emptyList())
            }
            missedRounds.clear()
        }
    }

    // ---- Round management --------------------------------------------------

    private fun beginRound(startDelayMs: Long) {
        if (!userStarted) return
        val gen = ++roundGeneration
        stopListener()
        releaseLock()
        activeServices.clear()
        resolvingOrQueued.clear()
        pendingInfos.clear()
        queue.clear()
        resolving = false
        resolveAttempts.clear()
        roundSeen.clear()
        roundFinished = false
        finishCheckScheduled = false
        roundStartMs = SystemClock.elapsedRealtime()
        if (startDelayMs <= 0) {
            startListener(gen)
        } else {
            main.postDelayed({
                if (gen == roundGeneration) startListener(gen)
            }, startDelayMs)
        }
    }

    private fun cancelRound() {
        roundGeneration++
        roundFinished = true
        finishCheckScheduled = false
        stopListener()
        activeServices.clear()
        resolvingOrQueued.clear()
        pendingInfos.clear()
        queue.clear()
        resolving = false
        resolveAttempts.clear()
        roundSeen.clear()
    }

    private fun startListener(gen: Int) {
        if (gen != roundGeneration || !userStarted || currentListener != null) return
        acquireLock()
        val listener = createListener(gen)
        currentListener = listener
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            Log.d(TAG, "Discovery round $gen started")
            // Ensure the round gets finalized (and the next round scheduled) even if
            // no services are found at all.
            maybeFinishRound()
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices failed", e)
            currentListener = null
            releaseLock()
            scheduleListenerRetry(gen)
        }
    }

    private fun scheduleListenerRetry(gen: Int) {
        if (gen != roundGeneration || !userStarted) return
        main.postDelayed({
            if (gen == roundGeneration && userStarted && currentListener == null) startListener(gen)
        }, LISTENER_RETRY_MS)
    }

    private fun stopListener() {
        val listener = currentListener
        currentListener = null
        if (listener != null) {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
    }

    private fun createListener(gen: Int) = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.d(TAG, "onDiscoveryStarted")
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            val name = serviceInfo.serviceName
            main.post {
                if (gen == roundGeneration && userStarted) handleFound(serviceInfo)
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            val name = serviceInfo.serviceName
            main.post {
                if (gen == roundGeneration && userStarted) handleLost(name)
            }
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.d(TAG, "onDiscoveryStopped")
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "Start discovery failed: $errorCode")
            main.post {
                if (gen != roundGeneration) return@post
                currentListener = null
                releaseLock()
                scheduleListenerRetry(gen)
            }
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "Stop discovery failed: $errorCode")
            main.post {
                if (gen == roundGeneration) {
                    try {
                        nsd.stopServiceDiscovery(this)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    // ---- Service found / resolved / lost -----------------------------------

    private fun handleFound(info: NsdServiceInfo) {
        if (currentListener == null) return
        val name = info.serviceName
        roundSeen.add(name)
        pendingInfos[name] = info
        if (activeServices.add(name)) {
            resolveAttempts.remove(name)
            enqueueResolve(info)
        } else if (name !in speakers && name !in resolvingOrQueued) {
            // NSD re-announced a service we haven't managed to resolve yet: try again.
            enqueueResolve(info)
        }
    }

    private fun handleLost(name: String) {
        activeServices.remove(name)
        resolvingOrQueued.remove(name)
        pendingInfos.remove(name)
        queue.removeAll { it.serviceName == name }
        roundSeen.remove(name)
        resolveAttempts.remove(name)
        missedRounds.remove(name)
        val removed = speakers.remove(name)
        if (removed != null) onChanged(speakers.values.toList())
    }

    private fun enqueueResolve(info: NsdServiceInfo) {
        val name = info.serviceName
        if (!resolvingOrQueued.add(name)) return
        queue.addLast(info)
        processQueue()
    }

    private fun processQueue() {
        if (resolving || queue.isEmpty() || !userStarted || currentListener == null) return
        val info = queue.removeFirst()
        val name = info.serviceName
        val gen = roundGeneration
        resolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Resolve failed for $name: $errorCode")
                main.post {
                    if (gen == roundGeneration) onResolveFailedInternal(name)
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val speaker = toSpeaker(serviceInfo)
                Log.d(TAG, "Resolved $name -> $speaker")
                main.post {
                    if (gen == roundGeneration) onResolvedInternal(name, speaker)
                }
            }
        }
        try {
            @Suppress("DEPRECATION")
            nsd.resolveService(info, listener)
        } catch (e: Exception) {
            Log.w(TAG, "resolveService failed for $name", e)
            onResolveFailedInternal(name)
        }
    }

    private fun onResolvedInternal(name: String, speaker: Speaker?) {
        resolving = false
        resolvingOrQueued.remove(name)
        if (speaker != null && userStarted && name in activeServices) {
            resolveAttempts.remove(name)
            roundSeen.add(name)
            missedRounds[name] = 0
            val existing = speakers[name]
            if (existing != speaker) {
                speakers[name] = speaker
                onChanged(speakers.values.toList())
            }
        } else if (speaker == null) {
            scheduleResolveRetry(name)
        }
        processQueue()
        maybeFinishRound()
    }

    private fun onResolveFailedInternal(name: String) {
        resolving = false
        resolvingOrQueued.remove(name)
        scheduleResolveRetry(name)
        processQueue()
        maybeFinishRound()
    }

    private fun scheduleResolveRetry(name: String) {
        if (!userStarted || name !in activeServices || name in speakers) return
        val attempt = (resolveAttempts[name] ?: 0) + 1
        resolveAttempts[name] = attempt
        if (attempt > MAX_RESOLVE_RETRIES) {
            // Give up for this round; the next periodic round will try again.
            return
        }
        val delayMs = RESOLVE_RETRY_DELAYS.getOrElse(attempt - 1) { RESOLVE_RETRY_DELAYS.last() }
        val gen = roundGeneration
        main.postDelayed({
            if (gen == roundGeneration && userStarted && name in activeServices &&
                name !in speakers && name !in resolvingOrQueued
            ) {
                pendingInfos[name]?.let { enqueueResolve(it) }
            }
        }, delayMs)
    }

    // ---- End of round / periodic re-query ----------------------------------

    private fun maybeFinishRound() {
        val gen = roundGeneration
        if (!userStarted || roundFinished || gen == 0) return
        val elapsed = SystemClock.elapsedRealtime() - roundStartMs
        if (elapsed < ROUND_SETTLE_MS) {
            scheduleFinishCheck(gen, ROUND_SETTLE_MS - elapsed)
            return
        }
        if (resolving || queue.isNotEmpty()) return // called again when the resolve finishes
        val pending = activeServices.any { name ->
            name !in speakers && (resolveAttempts[name] ?: 0) <= MAX_RESOLVE_RETRIES
        }
        if (pending) {
            // A retry is still scheduled for an unresolved service.
            scheduleFinishCheck(gen, 500)
            return
        }
        finishRound(gen)
    }

    private fun scheduleFinishCheck(gen: Int, delayMs: Long) {
        if (finishCheckScheduled) return
        finishCheckScheduled = true
        main.postDelayed({
            if (gen == roundGeneration) {
                finishCheckScheduled = false
                maybeFinishRound()
            }
        }, delayMs)
    }

    private fun finishRound(gen: Int) {
        if (gen != roundGeneration || roundFinished) return
        roundFinished = true
        var changed = false
        val it = speakers.keys.iterator()
        while (it.hasNext()) {
            val name = it.next()
            if (name in roundSeen) {
                missedRounds[name] = 0
            } else {
                val missed = (missedRounds[name] ?: 0) + 1
                missedRounds[name] = missed
                if (missed >= STALE_ROUNDS) {
                    Log.d(TAG, "Removing $name (not seen for $missed rounds)")
                    it.remove()
                    missedRounds.remove(name)
                    changed = true
                }
            }
        }
        if (changed) onChanged(speakers.values.toList())
        // Send fresh mDNS queries so speakers whose replies were lost/late show up.
        main.postDelayed({
            if (gen == roundGeneration && userStarted) beginRound(startDelayMs = 350)
        }, RE_QUERY_INTERVAL_MS)
    }

    // ---- Network changes ---------------------------------------------------

    private fun registerNetworkWatcher() {
        if (networkCallback != null) return
        try {
            cm?.registerDefaultNetworkCallback(networkWatcher)
            networkCallback = networkWatcher
        } catch (e: Exception) {
            Log.w(TAG, "Network callback failed", e)
        }
    }

    private fun unregisterNetworkWatcher() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun onNetworkAvailable() {
        if (!userStarted) return
        // The callback fires immediately on registration; skip it if a round just began.
        if (!roundFinished && SystemClock.elapsedRealtime() - roundStartMs < 2500) return
        Log.d(TAG, "Network available — re-querying speakers")
        beginRound(startDelayMs = 350)
    }

    // ---- Mapping / locks ---------------------------------------------------

    @Suppress("DEPRECATION")
    private fun toSpeaker(info: NsdServiceInfo): Speaker? {
        val attrs = info.attributes ?: emptyMap()
        fun attr(key: String): String? =
            attrs[key]?.toString(Charsets.UTF_8)?.trim()?.takeIf { it.isNotEmpty() }

        val host = info.host?.hostAddress ?: return null
        val id = attr("id") ?: info.serviceName
        val name = attr("fn") ?: info.serviceName
        val model = attr("md") ?: "Google Cast device"
        val port = if (info.port > 0) info.port else 8009
        return Speaker(
            id = id,
            name = name,
            model = model,
            host = host,
            port = port,
            manual = false,
            serviceName = info.serviceName,
        )
    }

    private fun acquireLock() {
        try {
            val lock = wifi?.createMulticastLock("home-broadcast")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        } catch (e: Exception) {
            Log.w(TAG, "Multicast lock failed", e)
        }
    }

    private fun releaseLock() {
        try {
            multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    companion object {
        private const val TAG = "SpeakerDiscovery"
        private const val SERVICE_TYPE = "_googlecast._tcp"
        private const val LISTENER_RETRY_MS = 2000L
        private const val ROUND_SETTLE_MS = 4000L
        private const val RE_QUERY_INTERVAL_MS = 12_000L
        private const val STALE_ROUNDS = 2
        private const val MAX_RESOLVE_RETRIES = 3
        private val RESOLVE_RETRY_DELAYS = longArrayOf(500L, 1200L, 2500L)
    }
}
