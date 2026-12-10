package com.custom.xraydns

import android.app.Activity
import android.content.*
import android.graphics.Typeface
import android.net.TrafficStats
import android.net.Uri
import android.net.VpnService
import android.os.*
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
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

        selectedUri = prefs.getString("selected_uri", "") ?: ""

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
            val rawText = etAccountInput.text.toString().trim()
            val lines = rawText.lines()
                .map { it.trim() }
                .filter { it.startsWith("vless://") || it.startsWith("vmess://") || it.startsWith("trojan://") }

            if (lines.isNotEmpty()) {
                saveAccountsBatch(lines)
                selectedUri = lines.last()
                prefs.edit().putString("selected_uri", selectedUri).apply()
                regenerateJsonFromSelected()
                loadSavedAccounts()
                etAccountInput.text.clear()
                appendLog("[UI] ${lines.size} akun berhasil disimpan terpisah.")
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
     * Parser VLESS dengan FakeDNS (fakedns) agar resolusi DNS di HP instan dan
     * tidak pernah gagal karena UDP DNS operator yang diblokir.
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
        root.put("log", JSONObject().put("loglevel", "info"))

        // FakeDNS: langsung memberikan IP virtual 198.18.x.x untuk semua query DNS,
        // lalu sniffing Xray mengembalikan nama domain asli di sisi server VLESS!
        root.put("fakedns", JSONArray().put(JSONObject().apply {
            put("ipPool", "198.18.0.0/15")
            put("poolSize", 65535)
        }))

        root.put("dns", JSONObject().apply {
            put("servers", JSONArray().put("fakedns").put("8.8.8.8"))
            put("queryStrategy", "UseIPv4")
        })

        val socksInbound = JSONObject().apply {
            put("tag", "socks-in")
            put("port", 10808)
            put("listen", "127.0.0.1")
            put("protocol", "socks")
            put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            put("sniffing", JSONObject().apply {
                put("enabled", true)
                put("destOverride", JSONArray().put("http").put("tls").put("fakedns"))
                put("routeOnly", false)
            })
        }

        root.put("inbounds", JSONArray().put(socksInbound))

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
                    put("host", host)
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

        val rules = JSONArray()
        // Semua query DNS UDP/TCP ke port 53 ditangani oleh dns-out (FakeDNS)
        rules.put(JSONObject().apply {
            put("type", "field")
            put("port", 53)
            put("outboundTag", "dns-out")
        })
        // Trafik LAN lokal lewat direct (kecuali 198.18.0.0/15 yang merupakan FakeDNS!)
        rules.put(JSONObject().apply {
            put("type", "field")
            put("ip", JSONArray()
                .put("127.0.0.0/8")
                .put("10.0.0.0/8")
                .put("172.16.0.0/12")
                .put("192.168.0.0/16")
            )
            put("outboundTag", "direct")
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "AsIs")
            put("rules", rules)
        })

        return root.toString(2)
    }

    private fun saveAccountsBatch(uris: List<String>) {
        val list = JSONArray(prefs.getString("saved_accounts", "[]"))
        for (u in uris) {
            list.put(u)
        }
        prefs.edit().putString("saved_accounts", list.toString()).apply()
    }

    private fun deleteAccountAt(index: Int) {
        val list = JSONArray(prefs.getString("saved_accounts", "[]"))
        val newList = JSONArray()
        var deletedUri = ""
        for (i in 0 until list.length()) {
            if (i == index) {
                deletedUri = list.getString(i)
            } else {
                newList.put(list.getString(i))
            }
        }
        prefs.edit().putString("saved_accounts", newList.toString()).apply()
        if (deletedUri == selectedUri) {
            selectedUri = if (newList.length() > 0) newList.getString(0) else ""
            prefs.edit().putString("selected_uri", selectedUri).apply()
            if (selectedUri.isNotEmpty()) {
                regenerateJsonFromSelected()
            } else {
                etJsonEditor.setText("")
            }
        }
        loadSavedAccounts()
    }

    private fun loadSavedAccounts() {
        accountListContainer.removeAllViews()
        val hasInitialized = prefs.getBoolean("initialized_default", false)
        val list = JSONArray(prefs.getString("saved_accounts", "[]"))

        // Hanya masukkan akun default sekali saat pertama kali instal aplikasi
        if (!hasInitialized && list.length() == 0) {
            val defaultUri = "vless://e5522d0f-a427-4d81-8ea5-4428abd53016@support.zoom.us:443?type=ws&security=tls&host=support.zoom.us.sg3.natss.my.id&sni=support.zoom.us.sg3.natss.my.id&path=%2Fvless&fp=chrome#Zoom"
            list.put(defaultUri)
            prefs.edit()
                .putString("saved_accounts", list.toString())
                .putBoolean("initialized_default", true)
                .apply()
        }

        if (list.length() == 0) {
            val emptyTv = TextView(this).apply {
                text = "Belum ada akun tersimpan. Tempel link di atas lalu klik + SIMPAN AKUN."
                setTextColor(0xFF8B949E.toInt())
                textSize = 12f
                setPadding(8, 12, 8, 12)
            }
            accountListContainer.addView(emptyTv)
            return
        }

        if (selectedUri.isEmpty()) {
            selectedUri = list.getString(0)
            prefs.edit().putString("selected_uri", selectedUri).apply()
            regenerateJsonFromSelected()
        }

        val density = resources.displayMetrics.density
        val marginPx = (8 * density).toInt()

        for (i in 0 until list.length()) {
            val uriStr = list.getString(i)
            val isSelected = (uriStr == selectedUri)
            val parsedUri = Uri.parse(uriStr)
            val rawLabel = parsedUri.fragment ?: parsedUri.host ?: "Akun #${i + 1}"
            val label = try { URLDecoder.decode(rawLabel, "UTF-8") } catch (_: Exception) { rawLabel }

            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(if (isSelected) 0xFF1F6FEB.toInt() else 0xFF161B22.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = marginPx
                }
            }

            val selectBtn = Button(this).apply {
                text = if (isSelected) "✓  $label [VLESS]  • AKTIF" else "○  $label [VLESS]"
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding((14 * density).toInt(), 0, (8 * density).toInt(), 0)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setTextColor(if (isSelected) 0xFFFFFFFF.toInt() else 0xFFC9D1D9.toInt())
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    (46 * density).toInt(),
                    1f
                )
                setOnClickListener {
                    selectedUri = uriStr
                    prefs.edit().putString("selected_uri", selectedUri).apply()
                    regenerateJsonFromSelected()
                    loadSavedAccounts()
                    appendLog("[AKUN] Dipilih: $label")
                }
            }

            val deleteBtn = Button(this).apply {
                text = "✕"
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setTextColor(if (isSelected) 0xFFFFFFFF.toInt() else 0xFF8B949E.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    (44 * density).toInt(),
                    (46 * density).toInt()
                )
                setOnClickListener {
                    deleteAccountAt(i)
                    appendLog("[AKUN] Dihapus: $label")
                }
            }

            rowLayout.addView(selectBtn)
            rowLayout.addView(deleteBtn)
            accountListContainer.addView(rowLayout)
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
