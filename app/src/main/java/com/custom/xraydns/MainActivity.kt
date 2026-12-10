package com.custom.xraydns

import android.app.Activity
import android.content.*
import android.net.TrafficStats
import android.net.Uri
import android.net.VpnService
import android.os.*
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder

class MainActivity : AppCompatActivity() {

    private lateinit var btnTabXray: Button
    private lateinit var btnTabXrayDns: Button
    private lateinit var panelXrayDns: LinearLayout
    private lateinit var etDnsResolver: EditText
    private lateinit var etDnsDomain: EditText
    private lateinit var etDnsPubkey: EditText

    private lateinit var etAccountInput: EditText
    private lateinit var etJsonEditor: EditText
    private lateinit var tvLineNumbers: TextView
    private lateinit var tvJsonToggleIcon: TextView
    private lateinit var bodyJsonEditor: LinearLayout
    private lateinit var accountListContainer: LinearLayout
    private lateinit var tvLogs: TextView
    private lateinit var scrollLogs: ScrollView
    private lateinit var btnConnect: Button
    private lateinit var btnPingTest: Button
    private lateinit var tvConnectionStatus: TextView
    private lateinit var tvTrafficStats: TextView

    private val configFile by lazy { File(filesDir, "xray_config.json") }
    private val prefs by lazy { getSharedPreferences("xraydns_prefs", Context.MODE_PRIVATE) }

    private var currentMode = "XRAY"
    private var isConnected = false
    private var selectedUri = ""
    private var baseTotalTx = 0L
    private var baseTotalRx = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val statsRunnable = object : Runnable {
        override fun run() {
            if (isConnected) {
                val tx = (TrafficStats.getTotalTxBytes() - baseTotalTx).coerceAtLeast(0L)
                val rx = (TrafficStats.getTotalRxBytes() - baseTotalRx).coerceAtLeast(0L)
                val txMb = String.format("%.2f", tx / (1024.0 * 1024.0))
                val rxMb = String.format("%.2f", rx / (1024.0 * 1024.0))
                tvTrafficStats.text = "↑ $txMb MB  ↓ $rxMb MB"
                handler.postDelayed(this, 1000)
            }
        }
    }

    private val logReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val msg = intent?.getStringExtra("msg") ?: return
            appendLog(msg)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnTabXray = findViewById(R.id.btnTabXray)
        btnTabXrayDns = findViewById(R.id.btnTabXrayDns)
        panelXrayDns = findViewById(R.id.panelXrayDns)
        etDnsResolver = findViewById(R.id.etDnsResolver)
        etDnsDomain = findViewById(R.id.etDnsDomain)
        etDnsPubkey = findViewById(R.id.etDnsPubkey)

        etAccountInput = findViewById(R.id.etAccountInput)
        etJsonEditor = findViewById(R.id.etJsonEditor)
        tvLineNumbers = findViewById(R.id.tvLineNumbers)
        tvJsonToggleIcon = findViewById(R.id.tvJsonToggleIcon)
        bodyJsonEditor = findViewById(R.id.bodyJsonEditor)
        accountListContainer = findViewById(R.id.accountListContainer)
        tvLogs = findViewById(R.id.tvLogs)
        scrollLogs = findViewById(R.id.scrollLogs)
        btnConnect = findViewById(R.id.btnConnect)
        btnPingTest = findViewById(R.id.btnPingTest)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        tvTrafficStats = findViewById(R.id.tvTrafficStats)

        etDnsResolver.setText(prefs.getString("dns_resolver", "8.8.8.8:53"))
        etDnsDomain.setText(prefs.getString("dns_domain", ""))
        etDnsPubkey.setText(prefs.getString("dns_pubkey", ""))

        setupTabs()
        setupJsonEditor()
        loadSavedAccounts()

        findViewById<TextView>(R.id.btnClearLog).setOnClickListener {
            tvLogs.text = ""
        }

        findViewById<Button>(R.id.btnPaste).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            etAccountInput.setText(text)
        }

        findViewById<Button>(R.id.btnSaveAccount).setOnClickListener {
            val rawUri = etAccountInput.text.toString().trim()
            if (rawUri.startsWith("vless://")) {
                saveAccount(rawUri)
                selectedUri = rawUri
                regenerateJsonFromSelected()
                etAccountInput.text.clear()
                appendLog("[UI] Akun disimpan & JSON diperbarui.")
            } else {
                Toast.makeText(this, "Masukkan link vless:// yang valid", Toast.LENGTH_SHORT).show()
            }
        }

        btnPingTest.setOnClickListener {
            if (selectedUri.isEmpty()) return@setOnClickListener
            val uri = Uri.parse(selectedUri)
            val host = uri.host ?: return@setOnClickListener
            val port = if (uri.port != -1) uri.port else 443
            btnPingTest.text = "⚡ Ping / Handshake Test • Menguji..."
            Thread {
                val start = System.currentTimeMillis()
                val res = try {
                    val socket = Socket()
                    socket.connect(InetSocketAddress(host, port), 3000)
                    socket.close()
                    "Respon: ${System.currentTimeMillis() - start} ms"
                } catch (e: Exception) {
                    "Gagal: ${e.message}"
                }
                runOnUiThread {
                    btnPingTest.text = "⚡ Ping / Handshake Test • $res"
                    appendLog("[PING] $host:$port -> $res")
                }
            }.start()
        }

        btnConnect.setOnClickListener {
            if (!isConnected) {
                saveDnsPrefs()
                if (!saveEditorToConfigFile()) return@setOnClickListener
                val vpnIntent = VpnService.prepare(this)
                if (vpnIntent != null) {
                    startActivityForResult(vpnIntent, 100)
                } else {
                    startXrayVpn()
                }
            } else {
                stopXrayVpn()
            }
        }

        val filter = IntentFilter("com.custom.xraydns.LOG")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(logReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(logReceiver, filter)
        }
    }

    private fun setupTabs() {
        btnTabXray.setOnClickListener { switchMode("XRAY") }
        btnTabXrayDns.setOnClickListener { switchMode("XRAYDNS") }
    }

    private fun switchMode(mode: String) {
        currentMode = mode
        if (mode == "XRAY") {
            btnTabXray.setBackgroundColor(0xFF1F6FEB.toInt())
            btnTabXray.setTextColor(0xFFFFFFFF.toInt())
            btnTabXrayDns.setBackgroundColor(0xFF0D1117.toInt())
            btnTabXrayDns.setTextColor(0xFF8B949E.toInt())
            panelXrayDns.visibility = View.GONE
            appendLog("[MODE] Beralih ke mode Xray Standar")
        } else {
            btnTabXrayDns.setBackgroundColor(0xFF1F6FEB.toInt())
            btnTabXrayDns.setTextColor(0xFFFFFFFF.toInt())
            btnTabXray.setBackgroundColor(0xFF0D1117.toInt())
            btnTabXray.setTextColor(0xFF8B949E.toInt())
            panelXrayDns.visibility = View.VISIBLE
            appendLog("[MODE] Beralih ke mode XrayDNS (SlowDNS + Xray)")
        }
        if (selectedUri.isNotEmpty()) {
            regenerateJsonFromSelected()
        }
    }

    private fun saveDnsPrefs() {
        prefs.edit()
            .putString("dns_resolver", etDnsResolver.text.toString().trim())
            .putString("dns_domain", etDnsDomain.text.toString().trim())
            .putString("dns_pubkey", etDnsPubkey.text.toString().trim())
            .apply()
    }

    private fun regenerateJsonFromSelected() {
        if (selectedUri.isEmpty()) return
        val json = parseVlessToXrayJson(selectedUri, currentMode == "XRAYDNS")
        etJsonEditor.setText(json)
        configFile.writeText(json)
        updateLineNumbers()
    }

    private fun setupJsonEditor() {
        findViewById<LinearLayout>(R.id.headerJsonEditor).setOnClickListener {
            val isVisible = bodyJsonEditor.visibility == View.VISIBLE
            bodyJsonEditor.visibility = if (isVisible) View.GONE else View.VISIBLE
            tvJsonToggleIcon.text = if (isVisible) "▼" else "▲"
        }

        etJsonEditor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateLineNumbers()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        findViewById<Button>(R.id.btnFormatJson).setOnClickListener {
            try {
                val formatted = JSONObject(etJsonEditor.text.toString()).toString(2)
                etJsonEditor.setText(formatted)
                updateLineNumbers()
            } catch (e: Exception) {
                Toast.makeText(this, "JSON Error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnSaveJson).setOnClickListener {
            if (saveEditorToConfigFile()) {
                appendLog("[JSON] Konfigurasi kustom disimpan.")
                Toast.makeText(this, "JSON tersimpan!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun saveEditorToConfigFile(): Boolean {
        return try {
            val parsed = JSONObject(etJsonEditor.text.toString())
            configFile.writeText(parsed.toString(2))
            true
        } catch (e: Exception) {
            Toast.makeText(this, "JSON tidak valid: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun updateLineNumbers() {
        val lineCount = etJsonEditor.lineCount.coerceAtLeast(1)
        val sb = StringBuilder()
        for (i in 1..lineCount) {
            sb.append(i).append("\n")
        }
        tvLineNumbers.text = sb.toString().trimEnd()
    }

    /**
     * Konfigurasi Xray 26.11.9:
     * - Inbound SOCKS (10808) + Inbound DNS dokodemo-door (10853)
     * - Independent wsSettings.host (sesuai standar Xray 26.x)
     * - Routing DNS terowongan penuh via proxy agar internet tidak macet DNS
     */
    private fun parseVlessToXrayJson(uriString: String, isXrayDnsMode: Boolean): String {
        val uri = Uri.parse(uriString)
        val uuid = uri.userInfo ?: ""
        val address = if (isXrayDnsMode) "127.0.0.1" else (uri.host ?: "")
        val port = if (isXrayDnsMode) 7000 else (if (uri.port != -1) uri.port else 443)

        val network = uri.getQueryParameter("type") ?: "ws"
        val security = if (isXrayDnsMode) "none" else (uri.getQueryParameter("security") ?: "tls")
        val host = uri.getQueryParameter("host") ?: (uri.host ?: "")
        val sni = uri.getQueryParameter("sni") ?: host
        val rawPath = uri.getQueryParameter("path") ?: "/"
        val path = URLDecoder.decode(rawPath, "UTF-8")
        val fp = uri.getQueryParameter("fp") ?: "chrome"

        val root = JSONObject()
        root.put("log", JSONObject().put("loglevel", "warning"))

        // DNS server lewat proxy
        root.put("dns", JSONObject().apply {
            put("servers", JSONArray().put("8.8.8.8").put("1.1.1.1"))
            put("queryStrategy", "UseIPv4")
        })

        // 1. SOCKS5 Inbound untuk trafik TCP/UDP dari tun2socks
        val socksInbound = JSONObject().apply {
            put("tag", "socks-in")
            put("port", 10808)
            put("listen", "127.0.0.1")
            put("protocol", "socks")
            put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            put("sniffing", JSONObject().apply {
                put("enabled", true)
                put("destOverride", JSONArray().put("http").put("tls").put("quic"))
            })
        }

        // 2. DNS Inbound (dokodemo-door) pada port 10853 untuk menangani semua query DNS
        val dnsInbound = JSONObject().apply {
            put("tag", "dns-in")
            put("port", 10853)
            put("listen", "127.0.0.1")
            put("protocol", "dokodemo-door")
            put("settings", JSONObject().apply {
                put("address", "8.8.8.8")
                put("port", 53)
                put("network", "tcp,udp")
            })
        }

        root.put("inbounds", JSONArray().put(socksInbound).put(dnsInbound))

        val userObj = JSONObject().apply {
            put("id", uuid)
            put("encryption", "none")
        }
        val vnextObj = JSONObject().apply {
            put("address", address)
            put("port", port)
            put("users", JSONArray().put(userObj))
        }
        val streamSettings = JSONObject().apply {
            put("network", network)
            put("security", security)
            if (security == "tls") {
                put("tlsSettings", JSONObject().apply {
                    put("serverName", sni)
                    put("fingerprint", fp)
                    put("alpn", JSONArray().put("http/1.1"))
                })
            }
            if (network == "ws") {
                put("wsSettings", JSONObject().apply {
                    put("path", path)
                    put("host", host) // Standar baru Xray 26.11.9
                })
            }
        }
        val proxyOutbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vless")
            put("settings", JSONObject().put("vnext", JSONArray().put(vnextObj)))
            put("streamSettings", streamSettings)
        }

        val outbounds = JSONArray()
            .put(proxyOutbound)
            .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
            .put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
        root.put("outbounds", outbounds)

        // Routing:
        // - Paket masuk dari dns-in atau port 53 diproses oleh dns-out
        // - Semua trafik lainnya wajib melewati proxy
        val rules = JSONArray()
        rules.put(JSONObject().apply {
            put("type", "field")
            put("inboundTag", JSONArray().put("dns-in"))
            put("outboundTag", "dns-out")
        })
        rules.put(JSONObject().apply {
            put("type", "field")
            put("port", 53)
            put("outboundTag", "dns-out")
        })
        rules.put(JSONObject().apply {
            put("type", "field")
            put("ip", JSONArray().put("geoip:private"))
            put("outboundTag", "direct")
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "IPIfNonMatch")
            put("rules", rules)
        })

        return root.toString(2)
    }

    private fun saveAccount(uri: String) {
        val list = JSONArray(prefs.getString("saved_accounts", "[]"))
        list.put(uri)
        prefs.edit().putString("saved_accounts", list.toString()).apply()
        loadSavedAccounts()
    }

    private fun loadSavedAccounts() {
        accountListContainer.removeAllViews()
        val list = JSONArray(prefs.getString("saved_accounts", "[]"))
        if (list.length() == 0) {
            val defaultUri = "vless://e5522d0f-a427-4d81-8ea5-4428abd53016@support.zoom.us:443?type=ws&security=tls&host=support.zoom.us.sg3.natss.my.id&sni=support.zoom.us.sg3.natss.my.id&path=%2Fvless&fp=chrome#Zoom"
            list.put(defaultUri)
            prefs.edit().putString("saved_accounts", list.toString()).apply()
        }

        for (i in 0 until list.length()) {
            val uriStr = list.getString(i)
            if (i == 0 && selectedUri.isEmpty()) {
                selectedUri = uriStr
                regenerateJsonFromSelected()
            }
            val label = Uri.parse(uriStr).fragment ?: "Akun #${i + 1}"
            val itemBtn = Button(this).apply {
                text = "✓ $label [VLESS]"
                isAllCaps = false
                setBackgroundColor(0xFF161B22.toInt())
                setTextColor(0xFFE6EDF3.toInt())
                setOnClickListener {
                    selectedUri = uriStr
                    regenerateJsonFromSelected()
                    appendLog("[AKUN] Memilih: $label")
                }
            }
            accountListContainer.addView(itemBtn)
        }
    }

    private fun appendLog(text: String) {
        runOnUiThread {
            tvLogs.append("$text\n")
            scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == Activity.RESULT_OK) {
            startXrayVpn()
        }
    }

    private fun startXrayVpn() {
        val intent = Intent(this, DnsVpnService::class.java).apply {
            action = "START"
            putExtra("MODE", currentMode)
            putExtra("DNS_RESOLVER", etDnsResolver.text.toString().trim())
            putExtra("DNS_DOMAIN", etDnsDomain.text.toString().trim())
            putExtra("DNS_PUBKEY", etDnsPubkey.text.toString().trim())
        }
        startService(intent)
        isConnected = true

        baseTotalTx = TrafficStats.getTotalTxBytes()
        baseTotalRx = TrafficStats.getTotalRxBytes()
        handler.post(statsRunnable)

        btnConnect.text = "DISCONNECT"
        btnConnect.setBackgroundColor(0xFFDA3633.toInt())
        tvConnectionStatus.text = "■ CONNECTED • $currentMode"
    }

    private fun stopXrayVpn() {
        val intent = Intent(this, DnsVpnService::class.java).apply {
            action = "STOP"
        }
        startService(intent)
        isConnected = false
        handler.removeCallbacks(statsRunnable)

        btnConnect.text = "CONNECT"
        btnConnect.setBackgroundColor(0xFF238636.toInt())
        tvConnectionStatus.text = "■ DISCONNECTED"
    }

    override fun onDestroy() {
        unregisterReceiver(logReceiver)
        handler.removeCallbacks(statsRunnable)
        super.onDestroy()
    }
}
