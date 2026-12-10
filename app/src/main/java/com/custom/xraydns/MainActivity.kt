package com.custom.xraydns

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

class MainActivity : AppCompatActivity() {

    private lateinit var etAccountInput: EditText
    private lateinit var etJsonEditor: EditText
    private lateinit var tvLineNumbers: TextView
    private lateinit var tvJsonToggleIcon: TextView
    private lateinit var bodyJsonEditor: LinearLayout
    private lateinit var accountListContainer: LinearLayout
    private lateinit var tvLogs: TextView
    private lateinit var btnConnect: Button
    private lateinit var tvConnectionStatus: TextView

    private val configFile by lazy { File(filesDir, "xray_config.json") }
    private val prefs by lazy { getSharedPreferences("xraydns_prefs", Context.MODE_PRIVATE) }
    private var isConnected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etAccountInput = findViewById(R.id.etAccountInput)
        etJsonEditor = findViewById(R.id.etJsonEditor)
        tvLineNumbers = findViewById(R.id.tvLineNumbers)
        tvJsonToggleIcon = findViewById(R.id.tvJsonToggleIcon)
        bodyJsonEditor = findViewById(R.id.bodyJsonEditor)
        accountListContainer = findViewById(R.id.accountListContainer)
        tvLogs = findViewById(R.id.tvLogs)
        btnConnect = findViewById(R.id.btnConnect)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)

        setupJsonEditor()
        loadSavedAccounts()

        // Muat config yang ada atau default dari akun Zoom jika belum ada
        if (configFile.exists()) {
            etJsonEditor.setText(configFile.readText())
        } else {
            val defaultUri = "vless://e5522d0f-a427-4d81-8ea5-4428abd53016@support.zoom.us:443?type=ws&security=tls&host=support.zoom.us.sg3.natss.my.id&sni=support.zoom.us.sg3.natss.my.id&path=%2Fvless&fp=chrome#Zoom"
            val json = parseVlessToXrayJson(defaultUri)
            configFile.writeText(json)
            etJsonEditor.setText(json)
        }
        updateLineNumbers()

        findViewById<Button>(R.id.btnPaste).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            etAccountInput.setText(text)
        }

        findViewById<Button>(R.id.btnSaveAccount).setOnClickListener {
            val rawUri = etAccountInput.text.toString().trim()
            if (rawUri.startsWith("vless://")) {
                saveAccount(rawUri)
                val generatedJson = parseVlessToXrayJson(rawUri)
                etJsonEditor.setText(generatedJson)
                configFile.writeText(generatedJson)
                updateLineNumbers()
                etAccountInput.text.clear()
                Toast.makeText(this, "Akun disimpan & JSON diperbarui", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Masukkan link vless:// yang valid", Toast.LENGTH_SHORT).show()
            }
        }

        btnConnect.setOnClickListener {
            if (!isConnected) {
                // Pastikan hasil editan JSON terakhir tersimpan sebelum connect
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
                Toast.makeText(this, "JSON tersimpan ke xray_config.json!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun saveEditorToConfigFile(): Boolean {
        return try {
            val parsed = JSONObject(etJsonEditor.text.toString())
            configFile.writeText(parsed.toString(2))
            true
        } catch (e: Exception) {
            Toast.makeText(this, "Format JSON tidak valid: ${e.message}", Toast.LENGTH_LONG).show()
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
     * Parser VLESS lengkap: mendukung host, sni, fp, alpn http/1.1, dan anti-loop routing
     */
    private fun parseVlessToXrayJson(uriString: String): String {
        val uri = Uri.parse(uriString)
        val uuid = uri.userInfo ?: ""
        val address = uri.host ?: ""
        val port = if (uri.port != -1) uri.port else 443
        val network = uri.getQueryParameter("type") ?: "ws"
        val security = uri.getQueryParameter("security") ?: "tls"
        val host = uri.getQueryParameter("host") ?: address
        val sni = uri.getQueryParameter("sni") ?: host
        val rawPath = uri.getQueryParameter("path") ?: "/"
        val path = URLDecoder.decode(rawPath, "UTF-8")
        val fp = uri.getQueryParameter("fp") ?: "chrome"

        val root = JSONObject()
        root.put("log", JSONObject().put("loglevel", "warning"))

        // Inbounds SOCKS lokal untuk tun2socks
        val socksInbound = JSONObject().apply {
            put("tag", "socks")
            put("port", 10808)
            put("listen", "127.0.0.1")
            put("protocol", "socks")
            put("settings", JSONObject().put("auth", "noauth").put("udp", true))
        }
        root.put("inbounds", JSONArray().put(socksInbound))

        // Outbound VLESS Proxy
        val userObj = JSONObject().apply {
            put("id", uuid)
            put("encryption", "none")
            put("flow", "")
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
                    put("allowInsecure", false)
                    put("fingerprint", fp)
                    put("alpn", JSONArray().put("http/1.1"))
                })
            }
            if (network == "ws") {
                put("wsSettings", JSONObject().apply {
                    put("path", path)
                    put("headers", JSONObject().put("Host", host))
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
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
        root.put("outbounds", outbounds)

        // Routing Bypass agar domain server/bug tidak berputar di TUN (anti 0,00 MB download)
        val bypassDomains = JSONArray().apply {
            put(address)
            if (sni != address) put(sni)
            if (host != address && host != sni) put(host)
        }
        val routingRule = JSONObject().apply {
            put("type", "field")
            put("domain", bypassDomains)
            put("outboundTag", "direct")
        }
        root.put("routing", JSONObject().apply {
            put("domainStrategy", "AsIs")
            put("rules", JSONArray().put(routingRule))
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
        for (i in 0 until list.length()) {
            val uriStr = list.getString(i)
            val label = Uri.parse(uriStr).fragment ?: "Akun #${i + 1}"
            val itemBtn = Button(this).apply {
                text = "✓ $label [VLESS]"
                isAllCaps = false
                setBackgroundColor(0xFF161B22.toInt())
                setTextColor(0xFFE6EDF3.toInt())
                setOnClickListener {
                    val json = parseVlessToXrayJson(uriStr)
                    etJsonEditor.setText(json)
                    configFile.writeText(json)
                    updateLineNumbers()
                    Toast.makeText(context, "Dipilih: $label", Toast.LENGTH_SHORT).show()
                }
            }
            accountListContainer.addView(itemBtn)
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
        }
        startService(intent)
        isConnected = true
        btnConnect.text = "DISCONNECT"
        btnConnect.setBackgroundColor(0xFFDA3633.toInt())
        tvConnectionStatus.text = "■ CONNECTED • Xray"
    }

    private fun stopXrayVpn() {
        val intent = Intent(this, DnsVpnService::class.java).apply {
            action = "STOP"
        }
        startService(intent)
        isConnected = false
        btnConnect.text = "CONNECT"
        btnConnect.setBackgroundColor(0xFF238636.toInt())
        tvConnectionStatus.text = "■ DISCONNECTED"
    }
}
