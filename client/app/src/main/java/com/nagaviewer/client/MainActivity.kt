package com.nagaviewer.client

import android.app.Activity
import android.app.AlertDialog
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.graphics.BitmapFactory
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException
import java.security.cert.CertificateException
import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection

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
    private lateinit var viewerPanel: LinearLayout
    private lateinit var viewerToolbar: View
    private lateinit var discoveryStatus: TextView
    private lateinit var emptyState: TextView
    private lateinit var viewerStatus: TextView
    private lateinit var viewerTitle: TextView
    private lateinit var serverList: LinearLayout
    private lateinit var manualAddress: EditText
    private lateinit var screenImage: ImageView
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        serverList = findViewById(R.id.serverList)
        manualAddress = findViewById(R.id.manualAddress)
        screenImage = findViewById(R.id.screenImage)
        fullscreenButton = findViewById(R.id.fullscreenButton)
        homePanel.isFocusableInTouchMode = true
        homePanel.requestFocus()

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
    }

    override fun onResume() {
        super.onResume()
        updateKeepScreenOn()
        startDiscovery()
    }

    override fun onPause() {
        stopDiscovery()
        updateKeepScreenOn(false)
        super.onPause()
    }

    override fun onDestroy() {
        stopCurrentStream()
        updateKeepScreenOn(false)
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
        val streamUrl = Uri.parse(endpoint.baseUrl).buildUpon()
            .appendPath("stream")
            .appendQueryParameter("pin", pin)
            .build()
            .toString()

        homePanel.visibility = View.GONE
        viewerPanel.visibility = View.VISIBLE
        updateKeepScreenOn()
        screenImage.setImageDrawable(null)
        viewerTitle.text = endpoint.name
        viewerStatus.text = "Connexion à ${endpoint.name}…"

        streamTask = streamExecutor.submit {
            var connection: HttpURLConnection? = null
            try {
                val pinnedFingerprint = certificateTrustStore.get(endpoint.storageId)
                    ?: throw CertificateException("Le certificat HTTPS du serveur n'a pas été vérifié.")
                val currentConnection = URL(streamUrl).openConnection() as HttpsURLConnection
                connection = currentConnection
                activeConnection = currentConnection
                currentConnection.sslSocketFactory =
                    ServerTls.pinnedSocketFactory(pinnedFingerprint)
                // La vérification d'empreinte remplace la vérification du nom d'hôte pour ce certificat local.
                currentConnection.hostnameVerifier = HostnameVerifier { _, _ -> true }
                currentConnection.connectTimeout = CONNECT_TIMEOUT_MS
                currentConnection.readTimeout = 0
                currentConnection.setRequestProperty("Accept", "multipart/x-mixed-replace")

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
                MjpegStreamReader(currentConnection.inputStream).readFrames { jpeg ->
                    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                        ?: throw IOException("Image JPEG invalide reçue du serveur.")
                    mainHandler.post {
                        if (streamGeneration.get() == generation && !isFinishing) {
                            screenImage.setImageBitmap(bitmap)
                        }
                    }
                }
                throw IOException("Le serveur a fermé le flux.")
            } catch (exception: Exception) {
                if (streamGeneration.get() == generation) {
                    viewerStatus.postIfCurrent(
                        generation,
                        "Flux interrompu : ${exception.message ?: "erreur réseau"}"
                    )
                }
            } finally {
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
        updateKeepScreenOn(false)
        homePanel.visibility = View.VISIBLE
        screenImage.setImageDrawable(null)
    }

    private fun updateKeepScreenOn(enabled: Boolean = viewerPanel.visibility == View.VISIBLE) {
        if (enabled) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @Suppress("DEPRECATION")
    private fun setFullscreen(enabled: Boolean) {
        if (isFullscreen == enabled) return
        isFullscreen = enabled
        viewerToolbar.visibility = if (enabled) View.GONE else View.VISIBLE
        val imageLayout = screenImage.layoutParams as ViewGroup.MarginLayoutParams
        val margin = if (enabled) 0 else (12 * resources.displayMetrics.density).toInt()
        imageLayout.setMargins(margin, margin, margin, margin)
        screenImage.layoutParams = imageLayout
        screenImage.clipToOutline = !enabled
        if (enabled) {
            screenImage.background = null
        } else {
            screenImage.setBackgroundResource(R.drawable.screen_frame)
        }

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

    companion object {
        private const val SERVICE_TYPE = "_naga-viewer._tcp."
        private const val DEFAULT_PORT = 5000
        private const val CONNECT_TIMEOUT_MS = 5000
    }
}
