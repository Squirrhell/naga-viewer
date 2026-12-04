package com.nagaviewer.client

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.Uri
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.view.SurfaceView
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.cert.CertificateException
import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

private data class ServerEndpoint(
    val name: String,
    val host: String,
    val port: Int
) {
    val storageId: String
        get() = "${host.lowercase(Locale.ROOT)}:$port"

    val baseUrl: String
        get() = "https://$host:$port"
}

class MainActivity : Activity() {
    private lateinit var nsdManager: NsdManager
    private lateinit var homePanel: LinearLayout
    private lateinit var viewerPanel: FrameLayout
    private lateinit var viewerToolbar: View
    private lateinit var discoveryStatus: TextView
    private lateinit var emptyState: TextView
    private lateinit var viewerStatus: TextView
    private lateinit var viewerTitle: TextView
    private lateinit var viewerFps: TextView
    private lateinit var serverList: LinearLayout
    private lateinit var manualAddress: EditText
    private lateinit var screenImage: SurfaceView
    private lateinit var fullscreenButton: Button
    private lateinit var pinStore: PinStore
    private lateinit var certificateTrustStore: CertificateTrustStore

    private val mainHandler = Handler(Looper.getMainLooper())
    private val streamExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val certificateExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val streamGeneration = AtomicLong()
    private val discoveredServers = LinkedHashMap<String, ServerEndpoint>()
    private val resolvingNames = mutableSetOf<String>()
    private val lostNames = mutableSetOf<String>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private val certificateChecksInProgress = mutableSetOf<String>()

    @Volatile
    private var activeConnection: HttpURLConnection? = null
    private var streamTask: Future<*>? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var discoveryActive = false
    private var resolvingService = false
    private var isFullscreen = false
    private var fpsFrameCount = 0
    private var fpsWindowStartMs = 0L

    private fun installCrashReporter() {
        val originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, exception ->
            saveCrashReport(exception)
            originalHandler?.uncaughtException(thread, exception)
        }
    }

    private fun saveCrashReport(exception: Throwable) {
        val writer = StringWriter()
        exception.printStackTrace(PrintWriter(writer))
        getSharedPreferences(CRASH_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(CRASH_KEY, writer.toString())
            .commit()
    }

    private fun showPreviousCrashReport() {
        val preferences = getSharedPreferences(CRASH_PREFERENCES, Context.MODE_PRIVATE)
        val report = preferences.getString(CRASH_KEY, null) ?: return
        preferences.edit().remove(CRASH_KEY).commit()
        val summary = report.lineSequence()
            .firstOrNull { it.startsWith("android.") || it.startsWith("java.") || it.startsWith("kotlin.") }
            ?: report.lineSequence().firstOrNull()
        AlertDialog.Builder(this)
            .setTitle("Erreur au démarrage précédent")
            .setMessage(summary ?: "Le rapport est vide.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun setFallbackScreen(exception: Throwable) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        panel.addView(TextView(this).apply {
            text = "Naga-Viewer ne peut pas démarrer"
            textSize = 20f
        })
        panel.addView(TextView(this).apply {
            text = exception.javaClass.simpleName + ": " + (exception.message ?: "erreur inconnue")
            textSize = 16f
            setPadding(0, 24, 0, 0)
        })
        setContentView(panel)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashReporter()
        try {
            setContentView(R.layout.activity_main)
            pinStore = PinStore(applicationContext)
            certificateTrustStore = CertificateTrustStore(applicationContext)
            nsdManager = getSystemService(NsdManager::class.java)
            homePanel = findViewById(R.id.homePanel)
            viewerPanel = findViewById(R.id.viewerPanel)
            viewerToolbar = findViewById(R.id.viewerToolbar)
            discoveryStatus = findViewById(R.id.discoveryStatus)
            emptyState = findViewById(R.id.emptyState)
            viewerStatus = findViewById(R.id.viewerStatus)
            viewerTitle = findViewById(R.id.viewerTitle)
            viewerFps = findViewById(R.id.viewerFps)
            serverList = findViewById(R.id.serverList)
            manualAddress = findViewById(R.id.manualAddress)
            screenImage = findViewById(R.id.screenImage)
            fullscreenButton = findViewById(R.id.fullscreenButton)
            homePanel.visibility = View.VISIBLE
            viewerPanel.visibility = View.GONE
            homePanel.isFocusableInTouchMode = true
            homePanel.requestFocus()
        } catch (exception: Throwable) {
            saveCrashReport(exception)
            setFallbackScreen(exception)
            return
        }

        findViewById<Button>(R.id.scanButton).setOnClickListener {
            stopDiscovery()
            startDiscovery()
        }
        findViewById<Button>(R.id.manualConnectButton).setOnClickListener {
            val endpoint = parseManualEndpoint(manualAddress.text.toString())
            if (endpoint == null) {
                manualAddress.error = "Entrez une adresse IP valide, avec le port si nécessaire."
            } else {
                requestPin(endpoint)
            }
        }
        findViewById<Button>(R.id.backButton).setOnClickListener { returnToServerList() }
        fullscreenButton.setOnClickListener { setFullscreen(!isFullscreen) }
        screenImage.setOnClickListener {
            if (isFullscreen) setFullscreen(false)
        }
        showPreviousCrashReport()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.postDelayed({
            if (!isFinishing) {
                try {
                    startDiscovery()
                } catch (exception: Throwable) {
                    saveCrashReport(exception)
                    discoveryStatus.text = "Découverte mDNS indisponible : ${exception.message ?: "erreur inconnue"}"
                }
            }
        }, 300)
    }

    override fun onPause() {
        stopDiscovery()
        super.onPause()
    }

    override fun onDestroy() {
        stopCurrentStream()
        streamExecutor.shutdownNow()
        certificateExecutor.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Use the system back callback on newer Android versions.")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (isFullscreen) {
            setFullscreen(false)
        } else if (viewerPanel.visibility == View.VISIBLE) {
            returnToServerList()
        } else {
            super.onBackPressed()
        }
    }

    private fun startDiscovery() {
        if (discoveryActive) return

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                runOnUiThread { discoveryStatus.text = "Recherche des serveurs sur le réseau local…" }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType?.trimEnd('.') != SERVICE_TYPE.trimEnd('.')) return
                runOnUiThread {
                    lostNames.remove(serviceInfo.serviceName)
                    queueResolution(serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                runOnUiThread {
                    lostNames.add(serviceInfo.serviceName)
                    discoveredServers.remove(serviceInfo.serviceName)
                    refreshServerList()
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                runOnUiThread {
                    if (discoveryListener === this) discoveryActive = false
                }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runOnUiThread {
                    if (discoveryListener === this) {
                        discoveryActive = false
                        discoveryStatus.text = "La découverte automatique a échoué ($errorCode). Essayez l'adresse IP."
                    }
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                runOnUiThread {
                    if (discoveryListener === this) {
                        discoveryActive = false
                        discoveryStatus.text = "Impossible d'arrêter la recherche mDNS ($errorCode)."
                    }
                }
            }
        }

        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            discoveryActive = true
        } catch (exception: RuntimeException) {
            discoveryListener = null
            discoveryStatus.text = "Découverte mDNS indisponible : ${exception.message ?: "erreur inconnue"}"
        }
    }

    private fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        if (!discoveryActive) return

        discoveryActive = false
        try {
            nsdManager.stopServiceDiscovery(listener)
        } catch (exception: IllegalArgumentException) {
            discoveryStatus.text = "La recherche mDNS était déjà arrêtée."
        }
    }

    private fun queueResolution(serviceInfo: NsdServiceInfo) {
        val name = serviceInfo.serviceName
        if (name in discoveredServers || !resolvingNames.add(name)) return

        resolveQueue.addLast(serviceInfo)
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolvingService || resolveQueue.isEmpty()) return
        resolvingService = true
        val requested = resolveQueue.removeFirst()

        try {
            nsdManager.resolveService(requested, object : NsdManager.ResolveListener {
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    mainHandler.post {
                        resolvingService = false
                        resolvingNames.remove(requested.serviceName)
                        val host = serviceInfo.host?.hostAddress
                        if (host != null && serviceInfo.port in 1..65535 &&
                            serviceInfo.serviceName !in lostNames) {
                            discoveredServers[serviceInfo.serviceName] =
                                ServerEndpoint(serviceInfo.serviceName, host, serviceInfo.port)
                            refreshServerList()
                        }
                        resolveNext()
                    }
                }

                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    mainHandler.post {
                        resolvingService = false
                        resolvingNames.remove(requested.serviceName)
                        discoveryStatus.text = "Impossible de résoudre ${requested.serviceName} ($errorCode)."
                        resolveNext()
                    }
                }
            })
        } catch (exception: IllegalArgumentException) {
            resolvingService = false
            resolvingNames.remove(requested.serviceName)
            discoveryStatus.text = "Impossible de résoudre ${requested.serviceName}."
            resolveNext()
        }
    }

    private fun refreshServerList() {
        serverList.removeAllViews()
        discoveredServers.values.forEach { endpoint ->
            val item = layoutInflater.inflate(R.layout.server_item, serverList, false)
            item.findViewById<TextView>(R.id.serverName).text = endpoint.name
            item.findViewById<TextView>(R.id.serverAddress).text = "${endpoint.host}:${endpoint.port}"
            item.setOnClickListener { requestPin(endpoint) }
            serverList.addView(item)
        }
        emptyState.visibility = if (discoveredServers.isEmpty()) View.VISIBLE else View.GONE
        discoveryStatus.text = if (discoveredServers.isEmpty()) {
            "Recherche mDNS active — vous pouvez aussi saisir une adresse IP."
        } else {
            "${discoveredServers.size} serveur(s) détecté(s)."
        }
    }

    private fun parseManualEndpoint(input: String): ServerEndpoint? {
        val raw = input.trim()
        if (raw.isEmpty()) return null

        val candidate = when {
            raw.startsWith("https://", ignoreCase = true) -> raw
            raw.contains("://") -> return null
            else -> "https://$raw"
        }
        val uri = Uri.parse(candidate)
        if (uri.scheme != "https" || uri.host.isNullOrBlank() ||
            uri.encodedAuthority?.contains('@') == true ||
            uri.path.orEmpty() !in listOf("", "/") || uri.query != null || uri.fragment != null) {
            return null
        }

        val port = if (uri.port == -1) DEFAULT_PORT else uri.port
        if (port !in 1..65535) return null
        val host = uri.host ?: return null
        if (host.contains(':')) return null
        return ServerEndpoint(host, host, port)
    }

    private fun requestPin(endpoint: ServerEndpoint) {
        val endpointId = endpoint.storageId
        if (!certificateChecksInProgress.add(endpointId)) return
        val rememberedFingerprint = certificateTrustStore.get(endpointId)

        certificateExecutor.submit {
            try {
                val fingerprint = ServerTls.inspectFingerprint(
                    endpoint.host,
                    endpoint.port,
                    CONNECT_TIMEOUT_MS
                )
                mainHandler.post {
                    certificateChecksInProgress.remove(endpointId)
                    if (isFinishing) return@post
                    if (rememberedFingerprint?.equals(fingerprint, ignoreCase = true) == true) {
                        requestPinAfterTrust(endpoint)
                    } else {
                        showCertificateTrustDialog(endpoint, fingerprint, rememberedFingerprint)
                    }
                }
            } catch (exception: IOException) {
                mainHandler.post {
                    certificateChecksInProgress.remove(endpointId)
                    showCertificateCheckError(exception)
                }
            } catch (exception: GeneralSecurityException) {
                mainHandler.post {
                    certificateChecksInProgress.remove(endpointId)
                    showCertificateCheckError(exception)
                }
            } catch (exception: IllegalArgumentException) {
                mainHandler.post {
                    certificateChecksInProgress.remove(endpointId)
                    showCertificateCheckError(exception)
                }
            }
        }
    }

    private fun showCertificateCheckError(exception: Exception) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("Vérification HTTPS impossible")
            .setMessage(
                "Impossible de vérifier le certificat du serveur. Vérifiez que le partage est " +
                    "activé et que le serveur utilise une version compatible.\n\n${exception.message.orEmpty()}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showCertificateTrustDialog(
        endpoint: ServerEndpoint,
        fingerprint: String,
        previousFingerprint: String?
    ) {
        val content = layoutInflater.inflate(R.layout.dialog_certificate_trust, null, false)
        content.findViewById<TextView>(R.id.certificateTrustMessage).text =
            if (previousFingerprint == null) {
                "Première connexion à ce serveur. Comparez l'empreinte ci-dessous avec celle " +
                    "affichée dans la fenêtre Naga-Viewer sur le PC. Ne continuez que si elles correspondent."
            } else {
                "Le certificat a changé depuis la dernière connexion. Cela peut être normal après " +
                    "une réinstallation; comparez la nouvelle empreinte avec celle affichée sur le PC.\n\n" +
                    "Ancienne empreinte : $previousFingerprint"
            }
        content.findViewById<TextView>(R.id.certificateFingerprint).text = fingerprint

        val dialog = AlertDialog.Builder(this)
            .setTitle("Vérifier l'identité de ${endpoint.name}")
            .setView(content)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Empreinte vérifiée", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(R.drawable.dialog_background)
            val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveButton.setBackgroundResource(R.drawable.button_primary)
            positiveButton.setTextColor(getColor(android.R.color.white))
            positiveButton.isAllCaps = false
            val negativeButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            negativeButton.setBackgroundResource(R.drawable.button_secondary)
            negativeButton.setTextColor(getColor(R.color.text_primary))
            negativeButton.isAllCaps = false
            positiveButton.setOnClickListener {
                try {
                    certificateTrustStore.trust(endpoint.storageId, fingerprint)
                } catch (exception: CertificateTrustStoreException) {
                    Toast.makeText(this, exception.message, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                requestPinAfterTrust(endpoint)
            }
        }
        dialog.show()
    }

    private fun requestPinAfterTrust(endpoint: ServerEndpoint) {
        val savedPin = try {
            pinStore.get(endpoint.storageId)
        } catch (exception: PinStoreException) {
            Toast.makeText(
                this,
                "Le PIN mémorisé est indisponible. Saisissez-le à nouveau.",
                Toast.LENGTH_LONG
            ).show()
            null
        }

        if (savedPin != null) {
            connect(endpoint, savedPin, rememberPin = true, usingRememberedPin = true)
            return
        }

        showPinDialog(endpoint)
    }

    private fun showPinDialog(endpoint: ServerEndpoint, message: String? = null) {
        val content = layoutInflater.inflate(R.layout.dialog_pin, null, false)
        val pinInput = content.findViewById<EditText>(R.id.pinInput)
        val rememberServer = content.findViewById<CheckBox>(R.id.rememberServer)
        val messageView = content.findViewById<TextView>(R.id.pinDialogMessage)
        if (!message.isNullOrBlank()) {
            messageView.text = message
            messageView.visibility = View.VISIBLE
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Connexion à ${endpoint.name}")
            .setView(content)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Se connecter", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(R.drawable.dialog_background)
            val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveButton.setBackgroundResource(R.drawable.button_primary)
            positiveButton.setTextColor(getColor(android.R.color.white))
            positiveButton.isAllCaps = false
            val negativeButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            negativeButton.setBackgroundResource(R.drawable.button_secondary)
            negativeButton.setTextColor(getColor(R.color.text_primary))
            negativeButton.isAllCaps = false
            positiveButton.setOnClickListener {
                val pin = pinInput.text.toString().trim()
                if (pin.isEmpty()) {
                    pinInput.error = "Saisissez le PIN affiché par le serveur."
                } else {
                    dialog.dismiss()
                    connect(endpoint, pin, rememberServer.isChecked)
                }
            }
        }
        dialog.show()
    }

    private fun connect(
        endpoint: ServerEndpoint,
        pin: String,
        rememberPin: Boolean,
        usingRememberedPin: Boolean = false
    ) {
        stopCurrentStream()
        val generation = streamGeneration.get()
        val sessionUrl = Uri.parse(endpoint.baseUrl).buildUpon()
            .appendPath("session")
            .appendQueryParameter("pin", pin)
            .build()
            .toString()

        homePanel.visibility = View.GONE
        viewerPanel.visibility = View.VISIBLE
        fpsFrameCount = 0
        fpsWindowStartMs = SystemClock.elapsedRealtime()
        viewerFps.text = "0 FPS"
        viewerTitle.text = endpoint.name
        viewerStatus.text = "Connexion à ${endpoint.name}…"

        streamTask = streamExecutor.submit {
            var connection: HttpURLConnection? = null
            var udpReader: UdpH264StreamReader? = null
            var decoder: MediaCodec? = null
            try {
                val pinnedFingerprint = certificateTrustStore.get(endpoint.storageId)
                    ?: throw CertificateException("Le certificat HTTPS du serveur n'a pas été vérifié.")
                val currentConnection = URL(sessionUrl).openConnection() as HttpsURLConnection
                connection = currentConnection
                activeConnection = currentConnection
                currentConnection.sslSocketFactory =
                    ServerTls.pinnedSocketFactory(pinnedFingerprint)
                currentConnection.hostnameVerifier = HostnameVerifier { _, _ -> true }
                currentConnection.connectTimeout = CONNECT_TIMEOUT_MS
                currentConnection.readTimeout = 0

                val responseCode = currentConnection.responseCode
                if (responseCode != HttpURLConnection.HTTP_OK) {
                    val response = currentConnection.errorStream?.bufferedReader()?.use { it.readText() }
                    if (responseCode == HttpURLConnection.HTTP_UNAUTHORIZED && usingRememberedPin) {
                        val storageWarning = try {
                            pinStore.remove(endpoint.storageId)
                            null
                        } catch (exception: PinStoreException) {
                            "L'ancien PIN n'a pas pu être effacé (${exception.message})."
                        }
                        mainHandler.post {
                            if (streamGeneration.get() == generation && !isFinishing) {
                                returnToServerList()
                                val message = listOfNotNull(
                                    "Le PIN mémorisé n'est plus valide. Saisissez le nouveau code.",
                                    storageWarning
                                ).joinToString("\n")
                                showPinDialog(endpoint, message)
                            }
                        }
                    }
                    val message = if (responseCode == HttpURLConnection.HTTP_UNAUTHORIZED) {
                        "PIN incorrect ou accès refusé."
                    } else {
                        "Le serveur a répondu HTTP $responseCode."
                    }
                    throw IOException(response?.takeIf { it.isNotBlank() } ?: message)
                }

                val session = JSONObject(currentConnection.inputStream.bufferedReader().use { it.readText() })
                val udpPort = session.getInt("udpPort")
                val token = session.getString("token")
                val streamFps = session.optInt("fps", 30).coerceIn(1, 120)

                val connectionMessage = if (rememberPin) {
                    try {
                        pinStore.save(endpoint.storageId, pin)
                        "Flux connecté — PIN mémorisé sur cette tablette."
                    } catch (exception: PinStoreException) {
                        "Flux connecté, mais le PIN n'a pas pu être mémorisé."
                    }
                } else {
                    "Flux connecté."
                }
                viewerStatus.postIfCurrent(generation, connectionMessage)

                var sps: ByteArray? = null
                var pps: ByteArray? = null
                val outputBufferInfo = MediaCodec.BufferInfo()
                var framePtsUs = 0L

                udpReader = UdpH264StreamReader(endpoint.host, udpPort, token)
                udpReader.read { accessUnit ->
                    var codecConfigurationChanged = false
                    splitAnnexBNals(accessUnit).forEach { nal ->
                        val payload = stripStartCode(nal)
                        when (payload.firstOrNull()?.toInt()?.and(0x1f)) {
                            7 -> {
                                if (sps?.contentEquals(payload) != true) codecConfigurationChanged = true
                                sps = payload
                            }
                            8 -> {
                                if (pps?.contentEquals(payload) != true) codecConfigurationChanged = true
                                pps = payload
                            }
                        }
                    }
                    if (codecConfigurationChanged && decoder != null) {
                        releaseDecoder(decoder)
                        decoder = null
                    }
                    if (decoder == null && sps != null && pps != null) {
                        val currentSps = sps!!
                        val currentPps = pps!!
                        val dimensions = parseSpsDimensions(currentSps)
                        val width = dimensions?.first ?: 1280
                        val height = dimensions?.second ?: 720
                        val format = MediaFormat.createVideoFormat("video/avc", width, height)
                        format.setByteBuffer("csd-0", ByteBuffer.wrap(withStartCode(currentSps)))
                        format.setByteBuffer("csd-1", ByteBuffer.wrap(withStartCode(currentPps)))
                        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                        format.setInteger(MediaFormat.KEY_PUSH_BLANK_BUFFERS_ON_STOP, 1)
                        val decoderSurface = prepareDecoderSurface(width, height, generation)
                        val names = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                            .filter { !it.isEncoder && it.supportedTypes.any { type -> type.equals("video/avc", ignoreCase = true) } }
                            .sortedBy {
                                it.name.contains("google", ignoreCase = true) ||
                                    it.name.startsWith("c2.android", ignoreCase = true)
                            }
                            .map { it.name }
                        var configured: MediaCodec? = null
                        for (name in names) {
                            var candidate: MediaCodec? = null
                            try {
                                candidate = MediaCodec.createByCodecName(name)
                                candidate!!.configure(format, decoderSurface, null, 0)
                                candidate!!.start()
                                configured = candidate
                                break
                            } catch (_: Exception) {
                                try { candidate?.release() } catch (_: Exception) { }
                            }
                        }
                        decoder = configured
                            ?: throw IOException("Aucun décodeur H.264 disponible sur cet appareil.")
                    }

                    val activeDecoder = decoder ?: return@read
                    val inputIndex = activeDecoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = activeDecoder.getInputBuffer(inputIndex)
                            ?: throw IOException("Tampon H.264 indisponible.")
                        input.clear()
                        input.put(accessUnit)
                        activeDecoder.queueInputBuffer(inputIndex, 0, accessUnit.size, framePtsUs, 0)
                        framePtsUs += 1_000_000L / streamFps
                    }

                    while (true) {
                        val outputIndex = activeDecoder.dequeueOutputBuffer(outputBufferInfo, 0)
                        if (outputIndex >= 0) activeDecoder.releaseOutputBuffer(outputIndex, true)
                        else break
                    }

                    fpsFrameCount++
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - fpsWindowStartMs
                    if (elapsed >= 1_000) {
                        val fps = (fpsFrameCount * 1_000L / elapsed).toInt().coerceAtLeast(0)
                        mainHandler.post {
                            if (streamGeneration.get() == generation && !isFinishing) {
                                viewerFps.text = "$fps FPS"
                            }
                        }
                        fpsFrameCount = 0
                        fpsWindowStartMs = now
                    }
                }
            } catch (exception: Exception) {
                if (streamGeneration.get() == generation) {
                    viewerStatus.postIfCurrent(
                        generation,
                        "Flux interrompu : ${exception.message ?: "erreur réseau"}"
                    )
                }
            } finally {
                udpReader?.leave()
                releaseDecoder(decoder)
                connection?.disconnect()
                if (activeConnection === connection) activeConnection = null
            }
        }
    }

    private fun TextView.postIfCurrent(generation: Long, text: String) {
        mainHandler.post {
            if (streamGeneration.get() == generation && !isFinishing) this.text = text
        }
    }

    private fun returnToServerList() {
        setFullscreen(false)
        stopCurrentStream()
        viewerPanel.visibility = View.GONE
        homePanel.visibility = View.VISIBLE
    }

    @Suppress("DEPRECATION")
    private fun setFullscreen(enabled: Boolean) {
        if (isFullscreen == enabled) return
        isFullscreen = enabled
        viewerToolbar.visibility = if (enabled) View.GONE else View.VISIBLE
        val imageLayout = screenImage.layoutParams as ViewGroup.MarginLayoutParams
        val density = resources.displayMetrics.density
        val sideMargin = (12 * density).toInt()
        val topMargin = if (enabled) 0 else (84 * density).toInt()
        imageLayout.setMargins(sideMargin, topMargin, sideMargin, sideMargin)
        screenImage.layoutParams = imageLayout
        val fpsLayout = viewerFps.layoutParams as ViewGroup.MarginLayoutParams
        val fpsTopMargin = if (enabled) (14 * density).toInt() else (86 * density).toInt()
        fpsLayout.setMargins(
            (14 * density).toInt(),
            fpsTopMargin,
            (14 * density).toInt(),
            (14 * density).toInt()
        )
        viewerFps.layoutParams = fpsLayout
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController
            val systemBars = WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            if (enabled) {
                controller?.hide(systemBars)
                controller?.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller?.show(systemBars)
            }
        } else {
            window.decorView.systemUiVisibility = if (enabled) {
                (View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
        fullscreenButton.contentDescription = if (enabled) {
            "Quitter le plein écran"
        } else {
            "Activer le plein écran"
        }
        screenImage.contentDescription = if (enabled) {
            "Écran partagé. Toucher pour quitter le plein écran."
        } else {
            "Écran partagé"
        }
    }

    private fun stopCurrentStream() {
        streamGeneration.incrementAndGet()
        activeConnection?.disconnect()
        activeConnection = null
        streamTask?.cancel(true)
        streamTask = null
    }

    private fun prepareDecoderSurface(width: Int, height: Int, generation: Long): android.view.Surface {
        val completed = CountDownLatch(1)
        var surface: android.view.Surface? = null
        var failure: RuntimeException? = null
        mainHandler.post {
            try {
                if (streamGeneration.get() != generation || isFinishing) {
                    failure = IllegalStateException("La connexion vidéo a été arrêtée.")
                } else {
                    screenImage.holder.setFixedSize(width, height)
                    surface = screenImage.holder.surface
                }
            } catch (exception: RuntimeException) {
                failure = exception
            } finally {
                completed.countDown()
            }
        }
        if (!completed.await(5, TimeUnit.SECONDS)) {
            throw IOException("Délai dépassé lors de la préparation de la surface vidéo.")
        }
        failure?.let { throw IOException("Impossible de préparer la surface vidéo.", it) }
        return surface?.takeIf { it.isValid }
            ?: throw IOException("La surface vidéo Android n'est pas disponible.")
    }

    private fun releaseDecoder(codec: MediaCodec?) {
        if (codec == null) return
        try {
            codec.stop()
        } catch (_: IllegalStateException) {
        } finally {
            codec.release()
        }
    }

    private fun stripStartCode(nal: ByteArray): ByteArray {
        return when {
            nal.size >= 4 && nal[0] == 0.toByte() && nal[1] == 0.toByte() &&
                nal[2] == 0.toByte() && nal[3] == 1.toByte() -> nal.copyOfRange(4, nal.size)
            nal.size >= 3 && nal[0] == 0.toByte() && nal[1] == 0.toByte() &&
                nal[2] == 1.toByte() -> nal.copyOfRange(3, nal.size)
            else -> nal
        }
    }

    private fun withStartCode(nal: ByteArray): ByteArray =
        byteArrayOf(0, 0, 0, 1) + nal

    private fun splitAnnexBNals(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Pair<Int, Int>>()
        var index = 0
        while (index <= data.size - 3) {
            when {
                index <= data.size - 4 && data[index] == 0.toByte() &&
                    data[index + 1] == 0.toByte() && data[index + 2] == 0.toByte() &&
                    data[index + 3] == 1.toByte() -> {
                    starts.add(index to 4)
                    index += 4
                }
                data[index] == 0.toByte() && data[index + 1] == 0.toByte() &&
                    data[index + 2] == 1.toByte() -> {
                    starts.add(index to 3)
                    index += 3
                }
                else -> index++
            }
        }
        return starts.mapIndexedNotNull { itemIndex, (start, prefixSize) ->
            val nalStart = start + prefixSize
            val nalEnd = starts.getOrNull(itemIndex + 1)?.first ?: data.size
            if (nalStart < nalEnd) data.copyOfRange(nalStart, nalEnd) else null
        }
    }

    private fun parseSpsDimensions(sps: ByteArray?): Pair<Int, Int>? {
        if (sps == null || sps.size < 8) return null
        val rbsp = removeEmulationPrevention(sps.copyOfRange(1, sps.size))
        var bit = 0
        fun readBits(count: Int): Int {
            var value = 0
            repeat(count) {
                value = (value shl 1) or ((rbsp[bit / 8].toInt() shr (7 - bit % 8)) and 1)
                bit++
            }
            return value
        }
        fun readUnsignedExpGolomb(): Int {
            var zeros = 0
            while (bit < rbsp.size * 8 && readBits(1) == 0) zeros++
            var value = 1 shl zeros
            if (zeros > 0) value += readBits(zeros)
            return value - 1
        }
        fun readSignedExpGolomb(): Int {
            val code = readUnsignedExpGolomb() + 1
            val sign = code and 1
            val value = (code + 1) shr 1
            return if (sign != 0) value else -value
        }

        return try {
            val profileIdc = readBits(8)
            readBits(8) // constraints
            readBits(8) // level_idc
            readUnsignedExpGolomb() // sps id
            var chromaFormat = 1
            if (profileIdc == 100 || profileIdc == 110 || profileIdc == 122 ||
                profileIdc == 244 || profileIdc == 44 || profileIdc == 83 ||
                profileIdc == 86 || profileIdc == 118 || profileIdc == 128
            ) {
                chromaFormat = readUnsignedExpGolomb()
                if (chromaFormat == 3) readBits(1)
                readUnsignedExpGolomb()
                readUnsignedExpGolomb()
                readBits(1)
                if (readBits(1) == 1) {
                    val scalingCount = if (chromaFormat != 3) 8 else 12
                    repeat(scalingCount) { index ->
                        if (readBits(1) == 1) {
                            var last = 8
                            var next = 8
                            repeat(if (index < 6) 16 else 64) {
                                if (next != 0) {
                                    val delta = readSignedExpGolomb()
                                    next = (last + delta + 256) % 256
                                }
                                if (next != 0) last = next
                            }
                        }
                    }
                }
            }
            readUnsignedExpGolomb() // log2_max_frame_num_minus4
            val picOrderCountType = readUnsignedExpGolomb()
            if (picOrderCountType == 0) readUnsignedExpGolomb()
            else if (picOrderCountType == 1) {
                readBits(1)
                readSignedExpGolomb()
                readSignedExpGolomb()
                repeat(readUnsignedExpGolomb()) { readSignedExpGolomb() }
            }
            readUnsignedExpGolomb()
            readBits(1)
            val picWidthInMbs = readUnsignedExpGolomb() + 1
            val picHeightInMapUnits = readUnsignedExpGolomb() + 1
            val frameMbsOnly = readBits(1)
            if (frameMbsOnly == 0) readBits(1)
            readBits(1)
            val hasCropping = readBits(1) == 1
            val cropLeft = if (hasCropping) readUnsignedExpGolomb() else 0
            val cropRight = if (hasCropping) readUnsignedExpGolomb() else 0
            val cropTop = if (hasCropping) readUnsignedExpGolomb() else 0
            val cropBottom = if (hasCropping) readUnsignedExpGolomb() else 0
            val chromaArrayType = chromaFormat
            val cropUnitX = if (chromaArrayType == 0) 1 else if (chromaArrayType == 3) 1 else 2
            val cropUnitY = if (chromaArrayType == 0) 2 - frameMbsOnly
                else (if (chromaArrayType == 1) 2 else 1) * (2 - frameMbsOnly)
            val width = picWidthInMbs * 16 - (cropLeft + cropRight) * cropUnitX
            val height = picHeightInMapUnits * 16 * (2 - frameMbsOnly) -
                (cropTop + cropBottom) * cropUnitY
            if (width <= 0 || height <= 0) null else Pair(width, height)
        } catch (_: Exception) {
            null
        }
    }

    private fun removeEmulationPrevention(data: ByteArray): ByteArray {
        val result = ArrayList<Byte>(data.size)
        var i = 0
        while (i < data.size) {
            if (i + 2 < data.size && data[i] == 0.toByte() &&
                data[i + 1] == 0.toByte() && data[i + 2] == 3.toByte()
            ) {
                result.add(0)
                result.add(0)
                i += 3
            } else {
                result.add(data[i])
                i++
            }
        }
        return result.toByteArray()
    }

    companion object {
        private const val SERVICE_TYPE = "_naga-viewer._tcp."
        private const val DEFAULT_PORT = 5000
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val CRASH_PREFERENCES = "naga_crash_report"
        private const val CRASH_KEY = "last_uncaught_exception"
    }
}
