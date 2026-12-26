package com.dualroute.app.core

import android.content.Context
import com.dualroute.app.model.LinkChecks
import com.dualroute.app.model.LinkSample
import com.dualroute.app.model.matchesProbe
import com.dualroute.app.model.MS_CHECK
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import com.dualroute.app.model.DualNetworkSnapshot
import com.dualroute.app.model.PhysicalLinkState
import com.dualroute.app.model.PhysicalNetworkInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.EmptyCoroutineContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.URL

/**
 * Tracks Wi-Fi, Cellular (actively kept alive on demand via requestNetwork), and Ethernet/Other
 * physical networks independently of Android's default route.
 *
 * Includes:
 * - 464XLAT (NAT64) IPv4 detection on IPv6-only cellular carriers
 * - Fallback HTTP 204 probe when the system does not report NET_CAPABILITY_VALIDATED
 * - Hysteresis callbacks for network loss & 3s stabilization on preferred-network recovery
 */
class NetworkTracker(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSnapshotChanged: (DualNetworkSnapshot, List<Network>) -> Unit,
    private val onNetworkLost: (kind: String, lostHandle: Long) -> Unit,
    private val onNetworkStabilized: (kind: String, readyHandle: Long) -> Unit,
) {
    companion object {
        private const val TAG = "DualRouteNetTracker"
        private const val RECOVERY_STABILIZE_MS = 3_000L
    }

    private var checks = LinkChecks()
    private val samples = mutableMapOf<Long, LinkSample>()

    fun configureChecks(value: LinkChecks) {
        val changed = synchronized(lock) {
            val affected = buildList {
                if (checks.wifi != value.wifi) wifiNet?.let { add("WIFI" to it) }
                if (checks.mobile != value.mobile) cellNet?.let { add("CELLULAR" to it) }
            }
            checks = value
            for ((kind, network) in affected) {
                val handle = network.networkHandle
                probeJobs.remove(handle)?.cancel()
                samples.remove(handle)
                cooldown.reset(handle)
                probePassed.remove(handle)
                if (kind == "WIFI") wifiInfo = wifiInfo.copy(linkSample = null, checkingLink = false)
                else cellInfo = cellInfo.copy(linkSample = null, checkingLink = false)
            }
            affected
        }
        for ((kind, net) in changed) {
            handleUpdate(kind, net, cm.getNetworkCapabilities(net), cm.getLinkProperties(net))
        }
    }

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()

    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var cellCallback: ConnectivityManager.NetworkCallback? = null
    private var otherCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularActivelyRequested = false

    private var wifiNet: Network? = null
    private var cellNet: Network? = null
    private var otherNet: Network? = null

    private var wifiInfo = PhysicalNetworkInfo()
    private var cellInfo = PhysicalNetworkInfo()
    private var otherInfo = PhysicalNetworkInfo()

    private val cooldown = LinkCooldown()
    private val probePassed = HashMap<Long, Boolean>()
    private val probeJobs = HashMap<Long, Job>()
    private val publicIpJobs = HashMap<String, Job>()
    private var wifiStabilizeJob: Job? = null
    private var cellStabilizeJob: Job? = null
    private var telephonySignalCallback: Any? = null
    private var telephonySignalTm: TelephonyManager? = null
    private var latestCellSignalDbm: Int? = null
    private var latestCellSignalLevel: Int? = null

    private var started = false

    fun start(requestCellularKeepAlive: Boolean) {
        synchronized(lock) {
            if (started) {
                updateCellularKeepAliveLocked(requestCellularKeepAlive)
                return
            }
            started = true
        }

        // Wi-Fi: registerNetworkCallback observes Wi-Fi passively (stays up whenever user connects Wi-Fi)
        val wifiReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val wCb = makeCallback("WIFI")
        wifiCallback = wCb
        runCatching { cm.registerNetworkCallback(wifiReq, wCb) }
            .onFailure { Log.w(TAG, "register wifi callback failed", it) }

        // Ethernet / Other physical interface
        val ethReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val oCb = makeCallback("OTHER")
        otherCallback = oCb
        runCatching { cm.registerNetworkCallback(ethReq, oCb) }
            .onFailure { Log.w(TAG, "register ethernet callback failed", it) }

        synchronized(lock) {
            updateCellularKeepAliveLocked(requestCellularKeepAlive)
        }
        registerCellularSignalListener()
        publishSnapshot()
    }

    fun updateCellularKeepAlive(needed: Boolean) {
        synchronized(lock) {
            if (!started) return
            if (cellCallback != null && cellularActivelyRequested == needed) return
            updateCellularKeepAliveLocked(needed)
        }
        publishSnapshot()
    }

    private fun updateCellularKeepAliveLocked(needed: Boolean) {
        cellCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        cellCallback = null
        cellularActivelyRequested = needed

        val cellReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cCb = makeCallback("CELLULAR")
        cellCallback = cCb

        if (needed) {
            // requestNetwork actively keeps cellular up while Wi-Fi is connected!
            runCatching { cm.requestNetwork(cellReq, cCb) }
                .onFailure {
                    Log.w(TAG, "requestNetwork(CELLULAR) failed, falling back to registerNetworkCallback", it)
                    cellularActivelyRequested = false
                    runCatching { cm.registerNetworkCallback(cellReq, cCb) }
                }
        } else {
            runCatching { cm.registerNetworkCallback(cellReq, cCb) }
                .onFailure { Log.w(TAG, "registerNetworkCallback(CELLULAR) failed", it) }
        }
    }

    fun stop() {
        synchronized(lock) {
            started = false
            wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            cellCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            otherCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            wifiCallback = null
            cellCallback = null
            otherCallback = null
            cellularActivelyRequested = false

            wifiNet = null
            cellNet = null
            otherNet = null
            wifiInfo = PhysicalNetworkInfo()
            cellInfo = PhysicalNetworkInfo()
            otherInfo = PhysicalNetworkInfo()
            samples.clear()
            cooldown.clear()
            probePassed.clear()
            probeJobs.values.forEach { it.cancel() }
            probeJobs.clear()
            publicIpJobs.values.forEach { it.cancel() }
            publicIpJobs.clear()
            wifiStabilizeJob?.cancel()
            cellStabilizeJob?.cancel()
            latestCellSignalDbm = null
            latestCellSignalLevel = null
        }
        unregisterCellularSignalListener()
        publishSnapshot()
    }

    private fun makeCallback(kind: String): ConnectivityManager.NetworkCallback {
        val flag = if (kind == "WIFI") {
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
        } else {
            0
        }
        return object : ConnectivityManager.NetworkCallback(flag) {
            override fun onAvailable(network: Network) {
                handleUpdate(kind, network, cm.getNetworkCapabilities(network), cm.getLinkProperties(network))
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                handleUpdate(kind, network, caps, cm.getLinkProperties(network))
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                handleUpdate(kind, network, cm.getNetworkCapabilities(network), lp)
            }

            override fun onLost(network: Network) {
                var lostHandle = 0L
                synchronized(lock) {
                    val h = network.networkHandle
                    samples.remove(h)
                    cooldown.reset(h)
                    probePassed.remove(h)
                    probeJobs.remove(h)?.cancel()
                    when (kind) {
                        "WIFI" -> if (wifiNet == network) {
                            lostHandle = h
                            publicIpJobs.remove(kind)?.cancel()
                            wifiNet = null
                            wifiInfo = PhysicalNetworkInfo()
                            wifiStabilizeJob?.cancel()
                        }
                        "CELLULAR" -> if (cellNet == network) {
                            lostHandle = h
                            publicIpJobs.remove(kind)?.cancel()
                            cellNet = null
                            cellInfo = PhysicalNetworkInfo()
                            cellStabilizeJob?.cancel()
                        }
                        "OTHER" -> if (otherNet == network) {
                            lostHandle = h
                            publicIpJobs.remove(kind)?.cancel()
                            otherNet = null
                            otherInfo = PhysicalNetworkInfo()
                        }
                    }
                }
                publishSnapshot()
                if (lostHandle != 0L) {
                    onNetworkLost(kind, lostHandle)
                }
            }
        }
    }

    private fun handleUpdate(
        kind: String,
        network: Network,
        caps: NetworkCapabilities?,
        lp: LinkProperties?,
    ) {
        val handle = network.networkHandle
        val hasV4 = hasIpv4(lp)
        val hasV6 = hasGlobalIpv6(lp)
        val localV4 = extractLocalIpv4(lp)
        val localV6 = extractGlobalIpv6(lp)
        val capsSignalDbm = caps?.signalStrength?.takeIf {
            it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && it in -140..-1
        }
        val cellSig = if (kind == "CELLULAR") readDataSignalStrength() else (null to null)
        val signalDbm = if (kind == "CELLULAR") {
            capsSignalDbm ?: cellSig.first ?: synchronized(lock) { latestCellSignalDbm }
        } else {
            capsSignalDbm
        }
        val signalLevel = if (kind == "CELLULAR") {
            cellSig.second ?: synchronized(lock) { latestCellSignalLevel }
        } else {
            null
        }
        val isRoaming = caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
        val downKbps = caps?.linkDownstreamBandwidthKbps ?: 0
        val dns = lp?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
        val sysValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val captivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
        val probeOk = synchronized(lock) { probePassed[handle] == true }

        val (simOp, simIso, netOp, netIso) = if (kind == "CELLULAR") {
            readDataCarrierInfo()
        } else {
            CarrierTuple("", "", "", "")
        }
        val wifiSsid = if (kind == "WIFI") readWifiSsid(caps) else ""

        val ready = (hasV4 || hasV6) && !captivePortal && (sysValidated || probeOk)
        val state = when {
            ready -> PhysicalLinkState.READY
            hasV4 || hasV6 -> PhysicalLinkState.VALIDATING
            else -> PhysicalLinkState.UNAVAILABLE
        }

        var info = PhysicalNetworkInfo(
            state = state,
            handle = handle,
            hasV4 = hasV4,
            hasV6 = hasV6,
            localIpv4 = localV4,
            localIpv6 = localV6,
            signalDbm = signalDbm,
            signalLevel = signalLevel,
            isRoaming = isRoaming,
            downKbps = downKbps,
            dnsServers = dns,
            validatedBySystem = sysValidated,
            validatedByProbe = probeOk,
            interfaceName = lp?.interfaceName.orEmpty(),
            wifiSsid = wifiSsid,
            simCarrierName = simOp,
            simCountryIso = simIso,
            carrierName = netOp,
            carrierCountryIso = netIso,
        )

        var becameReady = false
        synchronized(lock) {
            if (!started) return
            val prev = when (kind) {
                "WIFI" -> wifiInfo
                "CELLULAR" -> cellInfo
                else -> otherInfo
            }
            val oldHandle = prev.handle
            if (!info.sameExitPath(prev)) publicIpJobs.remove(kind)?.cancel()
            info = info.withPreviousExit(prev).copy(
                wifiSsid = wifiSsid.ifBlank { if (oldHandle == handle) prev.wifiSsid else "" },
                linkSample = samples[handle], checkingLink = probeJobs.containsKey(handle),
            )
            if (oldHandle != handle) {
                probeJobs.remove(oldHandle)?.cancel()
                samples.remove(oldHandle)
                cooldown.reset(oldHandle)
                probePassed.remove(oldHandle)
            }
            when (kind) {
                "WIFI" -> {
                    val wasReady = wifiInfo.isReady
                    wifiNet = network
                    wifiInfo = info
                    becameReady = !wasReady && info.isReady
                }
                "CELLULAR" -> {
                    val wasReady = cellInfo.isReady
                    cellNet = network
                    cellInfo = info
                    becameReady = !wasReady && info.isReady
                }
                "OTHER" -> {
                    otherNet = network
                    otherInfo = info
                }
            }

            if (sysValidated) cooldown.reset(handle)
            if (!ready && (hasV4 || hasV6) && !captivePortal && probeJobs[handle] == null &&
                cooldown.allowed(handle, android.os.SystemClock.elapsedRealtime())) {
                startCheckLocked(kind, network, manual = false)
            }
            if (becameReady) {
                scheduleStabilizationLocked(kind, handle)
            }
        }

        publishSnapshot()
    }

    private fun scheduleStabilizationLocked(kind: String, handle: Long) {
        if (kind == "WIFI") {
            wifiStabilizeJob?.cancel()
            wifiStabilizeJob = scope.launch {
                delay(RECOVERY_STABILIZE_MS)
                val stillReady = synchronized(lock) { wifiInfo.isReady && wifiInfo.handle == handle }
                if (stillReady) {
                    onNetworkStabilized("WIFI", handle)
                }
            }
        } else if (kind == "CELLULAR") {
            cellStabilizeJob?.cancel()
            cellStabilizeJob = scope.launch {
                delay(RECOVERY_STABILIZE_MS)
                val stillReady = synchronized(lock) { cellInfo.isReady && cellInfo.handle == handle }
                if (stillReady) {
                    onNetworkStabilized("CELLULAR", handle)
                }
            }
        }
    }

    fun verifyLink(mobile: Boolean) {
        synchronized(lock) {
            val net = (if (mobile) cellNet else wifiNet) ?: return
            if (!started || probeJobs.containsKey(net.networkHandle)) return
            cooldown.reset(net.networkHandle)
            startCheckLocked(if (mobile) "CELLULAR" else "WIFI", net, manual = true)
        }
        publishSnapshot()
    }

    private fun startCheckLocked(kind: String, network: Network, manual: Boolean) {
        val handle = network.networkHandle
        val pair = if (kind == "CELLULAR") checks.mobile else checks.wifi
        fun show(checking: Boolean) {
            fun PhysicalNetworkInfo.withStatus() = copy(checkingLink = checking, linkSample = samples[handle])
            when (kind) {
                "WIFI" -> wifiInfo = wifiInfo.withStatus()
                "CELLULAR" -> cellInfo = cellInfo.withStatus()
                else -> otherInfo = otherInfo.withStatus()
            }
        }
        show(true)
        probeJobs[handle] = scope.launch(Dispatchers.IO) {
            var sample: LinkSample? = null
            for (url in listOf(pair.main, pair.spare)) {
                if (url.isBlank()) break
                val start = android.os.SystemClock.elapsedRealtime()
                var code = 0
                val ok = boundRequest(network, url, 3000) { conn ->
                    code = conn.responseCode
                    val body = if (url == MS_CHECK && code == 200) conn.inputStream.use { stream ->
                        val bytes = java.io.ByteArrayOutputStream()
                        while (bytes.size() < 23) {
                            val next = stream.read()
                            if (next < 0) break
                            bytes.write(next)
                        }
                        bytes.toString("UTF-8")
                    } else ""
                    matchesProbe(url, code, body)
                } == true
                sample = LinkSample(url, url == pair.spare, code, android.os.SystemClock.elapsedRealtime() - start,
                    System.currentTimeMillis(), ok)
                if (ok) break
            }
            val result = sample ?: return@launch
            synchronized(lock) {
                if (!started || !isActive || probeJobs[handle] !== coroutineContext[Job]) return@launch
                probeJobs.remove(handle)
                samples[handle] = result
                show(false)
                // A user-initiated measurement must not change route eligibility.
                if (!manual) {
                    if (result.passed) {
                        cooldown.reset(handle)
                        probePassed[handle] = true
                    } else cooldown.failed(handle, android.os.SystemClock.elapsedRealtime())
                }
            }
            if (!manual && result.passed) {
                handleUpdate(kind, network, cm.getNetworkCapabilities(network), cm.getLinkProperties(network))
            } else publishSnapshot()
        }
    }

    private suspend fun <T> boundRequest(
        network: Network, url: String, timeout: Int, read: (HttpURLConnection) -> T,
    ): T? = cancellableProbe({ network.openConnection(URL(url)) as HttpURLConnection }) { conn ->
        conn.connectTimeout = timeout
        conn.readTimeout = timeout
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Connection", "close")
        read(conn)
    }

    @Volatile
    private var cachedPrivateDnsMode: String = "unknown"

    @Volatile
    private var lastPrivateDnsReadMs: Long = 0L

    private fun publishSnapshot() {
        val now = System.currentTimeMillis()
        val pdns = if (now - lastPrivateDnsReadMs > 5_000L || cachedPrivateDnsMode == "unknown") {
            readPrivateDnsMode().also {
                cachedPrivateDnsMode = it
                lastPrivateDnsReadMs = now
            }
        } else {
            cachedPrivateDnsMode
        }
        val snap: DualNetworkSnapshot
        val underlying: List<Network>
        synchronized(lock) {
            snap = DualNetworkSnapshot(
                wifi = wifiInfo,
                cellular = cellInfo,
                other = otherInfo,
                cellularRequested = cellularActivelyRequested,
                privateDnsMode = pdns,
            )
            underlying = listOfNotNull(wifiNet, cellNet, otherNet)
        }
        onSnapshotChanged(snap, underlying)
    }

    private data class CarrierTuple(
        val simOp: String,
        val simIso: String,
        val netOp: String,
        val netIso: String,
    )

    private fun readDataCarrierInfo(): CarrierTuple = runCatching {
        val tm = dataTelephonyManager() ?: return CarrierTuple("", "", "", "")
        CarrierTuple(
            simOp = tm.simOperatorName.orEmpty().trim(),
            simIso = tm.simCountryIso.orEmpty().trim().uppercase(),
            netOp = tm.networkOperatorName.orEmpty().trim(),
            netIso = tm.networkCountryIso.orEmpty().trim().uppercase(),
        )
    }.getOrDefault(CarrierTuple("", "", "", ""))

    private fun dataTelephonyManager(): TelephonyManager? {
        val baseTm = context.getSystemService(TelephonyManager::class.java) ?: return null
        val dataSubId = SubscriptionManager.getDefaultDataSubscriptionId()
        return if (dataSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            baseTm.createForSubscriptionId(dataSubId)
        } else {
            baseTm
        }
    }

    private fun extractSignalTuple(ss: SignalStrength?): Pair<Int?, Int?> {
        if (ss == null) return null to null
        val dbm = ss.cellSignalStrengths
            .map { it.dbm }
            .firstOrNull { it in -140..-1 }
        val level = ss.level.takeIf { it in 0..4 }
        return dbm to level
    }

    private fun readDataSignalStrength(): Pair<Int?, Int?> = runCatching {
        extractSignalTuple(dataTelephonyManager()?.signalStrength)
    }.getOrDefault(null to null)

    private fun registerCellularSignalListener() {
        val (initDbm, initLevel) = readDataSignalStrength()
        synchronized(lock) {
            if (initDbm != null) latestCellSignalDbm = initDbm
            if (initLevel != null) latestCellSignalLevel = initLevel
        }
        runCatching {
            val tm = dataTelephonyManager() ?: return
            val cb = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                    val (dbm, level) = extractSignalTuple(signalStrength)
                    var changed = false
                    synchronized(lock) {
                        if (dbm != latestCellSignalDbm || level != latestCellSignalLevel) {
                            latestCellSignalDbm = dbm
                            latestCellSignalLevel = level
                            if (cellNet != null) {
                                cellInfo = cellInfo.copy(
                                    signalDbm = dbm ?: cellInfo.signalDbm,
                                    signalLevel = level ?: cellInfo.signalLevel,
                                )
                                changed = true
                            }
                        }
                    }
                    if (changed) publishSnapshot()
                }
            }
            tm.registerTelephonyCallback(context.mainExecutor, cb)
            telephonySignalTm = tm
            telephonySignalCallback = cb
        }.onFailure { Log.w(TAG, "registerCellularSignalListener failed: ${it.message}") }
    }

    private fun unregisterCellularSignalListener() {
        runCatching {
            val cb = telephonySignalCallback as? TelephonyCallback
            if (cb != null) {
                telephonySignalTm?.unregisterTelephonyCallback(cb)
            }
        }
        telephonySignalCallback = null
        telephonySignalTm = null
    }

    private fun readPrivateDnsMode(): String = runCatching {
        Settings.Global.getString(context.contentResolver, "private_dns_mode") ?: "opportunistic"
    }.getOrDefault("unknown")

    fun refreshWifiSsid() {
        val net = synchronized(lock) { wifiNet } ?: return
        val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull()
        val ssid = readWifiSsid(caps)
        if (ssid.isNotEmpty()) {
            synchronized(lock) {
                if (wifiNet == net) {
                    wifiInfo = wifiInfo.copy(wifiSsid = ssid)
                }
            }
            publishSnapshot()
        }
    }

    @Suppress("DEPRECATION")
    private fun readWifiSsid(caps: NetworkCapabilities?): String {
        val fromCaps = (caps?.transportInfo as? WifiInfo)?.ssid
        val cleanedCaps = cleanSsid(fromCaps)
        if (cleanedCaps.isNotEmpty()) return cleanedCaps
        val wm = runCatching { context.applicationContext.getSystemService(WifiManager::class.java) }.getOrNull()
        return cleanSsid(runCatching { wm?.connectionInfo?.ssid }.getOrNull())
    }

    private fun cleanSsid(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim().removePrefix("\"").removeSuffix("\"").trim()
        if (trimmed.isEmpty() || trimmed.equals("<unknown ssid>", ignoreCase = true) || trimmed == "0x") {
            return ""
        }
        return trimmed
    }

    private data class ExitProbeResult(
        val publicIpv4: String,
        val publicIpv6: String,
        val region: String,
        val v4Ok: Boolean,
        val v6Ok: Boolean,
    )

    fun probePublicExitIps() {
        val targets = synchronized(lock) {
            listOfNotNull(
                wifiNet?.takeIf { wifiInfo.isReady }?.let { "WIFI" to it },
                cellNet?.takeIf { cellInfo.isReady }?.let { "CELLULAR" to it },
            )
        }
        for ((kind, net) in targets) {
            val handle = net.networkHandle
            synchronized(lock) {
                val live = if (kind == "WIFI") wifiInfo else cellInfo
                if (!started || !live.isReady || live.handle != handle || publicIpJobs[kind]?.isActive == true) return@synchronized
                if (kind == "WIFI") wifiInfo = wifiInfo.copy(probingPublicIp = true)
                if (kind == "CELLULAR") cellInfo = cellInfo.copy(probingPublicIp = true)
                publicIpJobs[kind] = scope.launch(Dispatchers.IO) {
                    val res = fetchDualStackExitOnNetwork(net)
                    val displayIp = res.publicIpv4.ifBlank { res.publicIpv6 }.ifBlank { "探测失败" }
                    synchronized(lock) {
                        if (!started || !isActive || publicIpJobs[kind] !== coroutineContext[Job]) return@launch
                        publicIpJobs.remove(kind)
                        if (kind == "WIFI" && wifiInfo.handle == handle) {
                            wifiInfo = wifiInfo.copy(
                                publicIp = displayIp,
                                publicIpv6 = res.publicIpv6,
                                publicRegion = res.region,
                                v4Reachable = res.v4Ok,
                                v6Reachable = res.v6Ok,
                                probingPublicIp = false,
                            )
                        } else if (kind == "CELLULAR" && cellInfo.handle == handle) {
                            cellInfo = cellInfo.copy(
                                publicIp = displayIp,
                                publicIpv6 = res.publicIpv6,
                                publicRegion = res.region,
                                v4Reachable = res.v4Ok,
                                v6Reachable = res.v6Ok,
                                probingPublicIp = false,
                            )
                        }
                    }
                    publishSnapshot()
                }
            }
        }
        publishSnapshot()
    }

    private suspend fun fetchDualStackExitOnNetwork(network: Network): ExitProbeResult {
        var ipv4 = ""
        var region = ""
        var v4Ok = false
        var ipv6 = ""
        var v6Ok = false

        boundRequest(network, "http://ip-api.com/json/?fields=status,query,countryCode,city&lang=zh-CN", 3500) { conn ->
            if (conn.responseCode == 200) {
                readExitBody(conn.inputStream)?.let(::parseIpApi)?.let { (address, location) ->
                    ipv4 = address
                    region = location
                    v4Ok = true
                }
            }
        }

        if (!v4Ok) {
            val trace4 = fetchCloudflareTrace(network, "https://1.1.1.1/cdn-cgi/trace", v6 = false)
            if (trace4 != null) {
                ipv4 = trace4.first
                v4Ok = true
                if (region.isBlank()) region = trace4.second
            }
        }

        // 2. Real IPv6 connectivity probe via Cloudflare literal IPv6 HTTPS endpoint
        val trace6 = fetchCloudflareTrace(network, "https://[2606:4700:4700::1111]/cdn-cgi/trace", v6 = true)
        if (trace6 != null) {
            ipv6 = trace6.first
            v6Ok = true
            if (region.isBlank()) region = trace6.second
        }

        return ExitProbeResult(
            publicIpv4 = ipv4,
            publicIpv6 = ipv6,
            region = region,
            v4Ok = v4Ok,
            v6Ok = v6Ok,
        )
    }

    private suspend fun fetchCloudflareTrace(network: Network, urlStr: String, v6: Boolean): Pair<String, String>? =
        boundRequest(network, urlStr, 3000) { conn ->
            if (conn.responseCode != 200) return@boundRequest null
            readExitBody(conn.inputStream)?.let { parseExitTrace(it, v6) }
        }

    private fun extractLocalIpv4(lp: LinkProperties?): String {
        if (lp == null) return ""
        val v4 = lp.linkAddresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
        if (!v4.isNullOrBlank()) return v4
        if (lp.nat64Prefix != null) {
            return "464XLAT"
        }
        return ""
    }

    private fun isTrueGlobalIpv6(a: java.net.InetAddress): Boolean {
        if (a !is Inet6Address) return false
        if (a.isLinkLocalAddress || a.isLoopbackAddress || a.isSiteLocalAddress || a.isAnyLocalAddress) return false
        val b0 = a.address[0].toInt() and 0xff
        // Exclude ULA fc00::/7 and deprecated site-local fec0::/10
        if ((b0 and 0xfe) == 0xfc) return false
        if (b0 == 0xfe && (a.address[1].toInt() and 0xc0) == 0xc0) return false
        return true
    }

    private fun extractGlobalIpv6(lp: LinkProperties?): String {
        if (lp == null) return ""
        return lp.linkAddresses.firstOrNull { isTrueGlobalIpv6(it.address) }?.address?.hostAddress.orEmpty()
    }

    private fun hasIpv4(lp: LinkProperties?): Boolean {
        if (lp == null) return false
        if (lp.linkAddresses.any { it.address is Inet4Address }) return true
        return lp.nat64Prefix != null
    }

    private fun hasGlobalIpv6(lp: LinkProperties?): Boolean {
        if (lp == null) return false
        return lp.linkAddresses.any { isTrueGlobalIpv6(it.address) }
    }
}

// Call on IO. A cancellation can arrive while a blocking response read is in progress.
// Never block the cancelling thread (it may hold the network tracker lock).
internal suspend fun <T> cancellableProbe(
    open: () -> HttpURLConnection, read: (HttpURLConnection) -> T,
): T? {
    currentCoroutineContext().ensureActive()
    val result = suspendCancellableCoroutine<T?> { continuation ->
        val conn = try {
            open()
        } catch (_: Exception) {
            continuation.resumeWith(Result.success(null))
            return@suspendCancellableCoroutine
        }
        val closed = AtomicBoolean()
        fun close() {
            if (closed.compareAndSet(false, true)) runCatching { conn.disconnect() }
        }
        continuation.invokeOnCancellation {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { close() }
        }
        val value = try {
            if (continuation.isActive) read(conn) else null
        } catch (_: Exception) {
            null
        } finally {
            close()
        }
        continuation.resumeWith(Result.success(value))
    }
    currentCoroutineContext().ensureActive()
    return result
}

// Called under NetworkTracker.lock. No periodic work or timers.
internal class LinkCooldown {
    private val failures = mutableMapOf<Long, Pair<Long, Long>>()
    fun allowed(handle: Long, now: Long) = now >= (failures[handle]?.second ?: 0L)
    fun failed(handle: Long, now: Long) {
        val delay = ((failures[handle]?.first ?: 7500L) * 2).coerceAtMost(60000L)
        failures[handle] = delay to (now + delay)
    }
    fun reset(handle: Long) { failures.remove(handle) }
    fun clear() = failures.clear()
}
