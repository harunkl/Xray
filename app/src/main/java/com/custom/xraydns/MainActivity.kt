package com.custom.xraydns

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.TrafficStats
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : AppCompatActivity() {
    private var isXrayDnsMode = true
    private var selectedAccountIndex = -1
    private val accountList = mutableListOf<Pair<String, String>>() // Pair(Label, URI)

    private var baseTxBytes = 0L
    private var baseRxBytes = 0L
    private val handler = Handler(Looper.getMainLooper())

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            launchVpnService()
        } else {
            Toast.makeText(this, "Izin VPN ditolak", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("xraydns_prefs", Context.MODE_PRIVATE)

        val modeXray = findViewById<TextView>(R.id.modeXray)
        val modeXrayDns = findViewById<TextView>(R.id.modeXrayDns)
        val panelSlowDns = findViewById<View>(R.id.panelSlowDns)

        val etDns = findViewById<EditText>(R.id.etDns)
        val etNameserver = findViewById<EditText>(R.id.etNameserver)
        val etPublicKey = findViewById<EditText>(R.id.etPublicKey)
        val etMtu = findViewById<EditText>(R.id.etMtu)
        val etXrayUri = findViewById<EditText>(R.id.etXrayUri)
        val containerAccounts = findViewById<LinearLayout>(R.id.containerSavedAccounts)

        // Muat pengaturan & daftar akun tersimpan
        isXrayDnsMode = prefs.getBoolean("isXrayDnsMode", true)
        etDns.setText(prefs.getString("dns", "8.8.8.8"))
        etNameserver.setText(prefs.getString("ns", ""))
        etPublicKey.setText(prefs.getString("pubkey", ""))
        etMtu.setText(prefs.getString("mtu", "1232"))

        loadAccountsFromPrefs(prefs)
        selectedAccountIndex = prefs.getInt("selectedAccountIndex", if (accountList.isNotEmpty()) 0 else -1)

        fun renderAccountList() {
            containerAccounts.removeAllViews()
            if (accountList.isEmpty()) {
                val emptyTv = TextView(this).apply {
                    text = "Belum ada akun tersimpan."
                    setTextColor(Color.parseColor("#6C7086"))
                    textSize = 12f
                    setPadding(16, 18, 16, 18)
                    setBackgroundColor(Color.parseColor("#1E202B"))
                }
                containerAccounts.addView(emptyTv)
                return
            }

            accountList.forEachIndexed { index, (label, uri) ->
                val isSelected = index == selectedAccountIndex
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(24, 18, 16, 18)
                    setBackgroundColor(if (isSelected) Color.parseColor("#2E3244") else Color.parseColor("#1E202B"))
                    val params = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    params.bottomMargin = 10
                    layoutParams = params
                }

                val tvInfo = TextView(this).apply {
                    val proto = if (uri.startsWith("vmess://")) "VMESS" else "VLESS"
                    val prefix = if (isSelected) "✓ " else "• "
                    text = "$prefix$label [$proto]"
                    setTextColor(if (isSelected) Color.parseColor("#A6E3A1") else Color.parseColor("#CDD6F4"))
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val btnDelete = TextView(this).apply {
                    text = "✕"
                    setTextColor(Color.parseColor("#F38BA8"))
                    textSize = 14f
                    setPadding(20, 4, 12, 4)
                    setOnClickListener {
                        accountList.removeAt(index)
                        if (selectedAccountIndex >= accountList.size) {
                            selectedAccountIndex = accountList.size - 1
                        }
                        saveAccountsToPrefs(prefs)
                        renderAccountList()
                    }
                }

                row.setOnClickListener {
                    selectedAccountIndex = index
                    prefs.edit().putInt("selectedAccountIndex", selectedAccountIndex).apply()
                    renderAccountList()
                }

                row.addView(tvInfo)
                row.addView(btnDelete)
                containerAccounts.addView(row)
            }
        }

        renderAccountList()

        // Pilihan Mode Xray vs XrayDNS
        fun updateModeUi() {
            if (isXrayDnsMode) {
                modeXrayDns.setBackgroundColor(Color.parseColor("#2E3244"))
                modeXrayDns.setTextColor(Color.WHITE)
                modeXray.setBackgroundColor(Color.TRANSPARENT)
                modeXray.setTextColor(Color.parseColor("#8E92A4"))
                panelSlowDns.visibility = View.VISIBLE
            } else {
                modeXray.setBackgroundColor(Color.parseColor("#2E3244"))
                modeXray.setTextColor(Color.WHITE)
                modeXrayDns.setBackgroundColor(Color.TRANSPARENT)
                modeXrayDns.setTextColor(Color.parseColor("#8E92A4"))
                panelSlowDns.visibility = View.GONE
            }
            prefs.edit().putBoolean("isXrayDnsMode", isXrayDnsMode).apply()
        }
        updateModeUi()

        modeXray.setOnClickListener { isXrayDnsMode = false; updateModeUi() }
        modeXrayDns.setOnClickListener { isXrayDnsMode = true; updateModeUi() }

        // Paste URI dari Clipboard
        findViewById<Button>(R.id.btnPasteUri).setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cb.primaryClip?.getItemAt(0)?.text?.toString()
            if (!clipText.isNullOrBlank()) {
                etXrayUri.setText(clipText.trim())
            }
        }

        // Simpan Akun ke Daftar
        findViewById<Button>(R.id.btnSaveAccount).setOnClickListener {
            val uri = etXrayUri.text.toString().trim()
            if (!uri.startsWith("vmess://") && !uri.startsWith("vless://")) {
                Toast.makeText(this, "Masukkan tautan vmess:// atau vless:// yang valid", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val label = XrayConfigBuilder.extractAccountLabel(uri)
            accountList.add(Pair(label, uri))
            selectedAccountIndex = accountList.size - 1
            saveAccountsToPrefs(prefs)
            etXrayUri.setText("")
            renderAccountList()
            Toast.makeText(this, "Akun '$label' disimpan", Toast.LENGTH_SHORT).show()
        }

        // Ping / Handshake Test
        val btnPingTest = findViewById<TextView>(R.id.btnPingTest)
        btnPingTest.setOnClickListener {
            btnPingTest.text = "⚡ Menguji koneksi..."
            Thread {
                val start = System.currentTimeMillis()
                val resultText = try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("1.1.1.1", 443), 3000)
                    }
                    val ms = System.currentTimeMillis() - start
                    "⚡ Ping / Handshake Test • Respon: ${ms} ms"
                } catch (e: Exception) {
                    "⚡ Ping / Handshake Test • Gagal (${e.message})"
                }
                runOnUiThread { btnPingTest.text = resultText }
            }.start()
        }

        // Tombol Connect / Disconnect
        val btnToggle = findViewById<Button>(R.id.btnConnectToggle)
        btnToggle.setOnClickListener {
            if (DnsVpnService.isRunning) {
                startService(Intent(this, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP))
            } else {
                saveInputs(prefs, etDns, etNameserver, etPublicKey, etMtu)
                prepareAndStartVpn()
            }
        }

        // Tombol Reconnect
        findViewById<Button>(R.id.btnReconnect).setOnClickListener {
            saveInputs(prefs, etDns, etNameserver, etPublicKey, etMtu)
            startService(Intent(this, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP))
            handler.postDelayed({ prepareAndStartVpn() }, 600)
        }

        // Listener Log & Status
        val tvLog = findViewById<TextView>(R.id.tvLogOutput)
        val scrollLog = findViewById<ScrollView>(R.id.scrollLog)
        DnsVpnService.onLogUpdated = { fullLog ->
            runOnUiThread {
                tvLog.text = fullLog
                scrollLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
            }
        }
        DnsVpnService.onStatusChanged = { connected ->
            runOnUiThread { updateConnectionUi(connected) }
        }

        startStatsUpdater()
    }

    private fun loadAccountsFromPrefs(prefs: android.content.SharedPreferences) {
        accountList.clear()
        val raw = prefs.getString("savedAccountsJson", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                accountList.add(Pair(obj.getString("label"), obj.getString("uri")))
            }
        } catch (_: Exception) {}
    }

    private fun saveAccountsToPrefs(prefs: android.content.SharedPreferences) {
        val arr = JSONArray()
        accountList.forEach { (label, uri) ->
            arr.put(JSONObject().put("label", label).put("uri", uri))
        }
        prefs.edit()
            .putString("savedAccountsJson", arr.toString())
            .putInt("selectedAccountIndex", selectedAccountIndex)
            .apply()
    }

    private fun saveInputs(
        prefs: android.content.SharedPreferences,
        dns: EditText, ns: EditText, pub: EditText, mtu: EditText
    ) {
        prefs.edit()
            .putString("dns", dns.text.toString())
            .putString("ns", ns.text.toString())
            .putString("pubkey", pub.text.toString())
            .putString("mtu", mtu.text.toString())
            .apply()
    }

    private fun prepareAndStartVpn() {
        val intent = VpnService.prepare(this)
        if (intent != null) {
            vpnPermissionLauncher.launch(intent)
        } else {
            launchVpnService()
        }
    }

    private fun launchVpnService() {
        val etUriText = findViewById<EditText>(R.id.etXrayUri).text.toString().trim()
        val activeUri = when {
            selectedAccountIndex in accountList.indices -> accountList[selectedAccountIndex].second
            etUriText.isNotEmpty() -> etUriText
            else -> {
                Toast.makeText(this, "Pilih atau simpan akun Xray terlebih dahulu", Toast.LENGTH_SHORT).show()
                return
            }
        }

        val dns = findViewById<EditText>(R.id.etDns).text.toString()
        val ns = findViewById<EditText>(R.id.etNameserver).text.toString()
        val pub = findViewById<EditText>(R.id.etPublicKey).text.toString()
        val mtu = findViewById<EditText>(R.id.etMtu).text.toString()

        val xrayJson = try {
            XrayConfigBuilder.buildFromUri(activeUri, isXrayDnsMode)
        } catch (e: Exception) {
            Toast.makeText(this, "Akun Xray tidak valid: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }

        baseTxBytes = TrafficStats.getTotalTxBytes()
        baseRxBytes = TrafficStats.getTotalRxBytes()

        val serviceIntent = Intent(this, DnsVpnService::class.java).apply {
            action = DnsVpnService.ACTION_START
            putExtra("isXrayDns", isXrayDnsMode)
            putExtra("dns", dns)
            putExtra("nameserver", ns)
            putExtra("publicKey", pub)
            putExtra("mtu", mtu)
            putExtra("xrayJson", xrayJson)
        }
        startService(serviceIntent)
    }

    private fun updateConnectionUi(connected: Boolean) {
        val tvStatus = findViewById<TextView>(R.id.tvStatus)
        val btnToggle = findViewById<Button>(R.id.btnConnectToggle)
        if (connected) {
            tvStatus.text = if (isXrayDnsMode) "■ CONNECTED • XrayDNS" else "■ CONNECTED • Xray"
            tvStatus.setTextColor(Color.parseColor("#A6E3A1"))
            btnToggle.text = "DISCONNECT"
            btnToggle.setBackgroundColor(Color.parseColor("#D20F39"))
        } else {
            tvStatus.text = "■ DISCONNECTED"
            tvStatus.setTextColor(Color.parseColor("#F38BA8"))
            btnToggle.text = "CONNECT"
            btnToggle.setBackgroundColor(Color.parseColor("#40A02B"))
        }
    }

    private fun startStatsUpdater() {
        val tvDuration = findViewById<TextView>(R.id.tvDuration)
        val tvTraffic = findViewById<TextView>(R.id.tvTraffic)

        handler.post(object : Runnable {
            override fun run() {
                if (DnsVpnService.isRunning) {
                    val elapsedSec = (System.currentTimeMillis() - DnsVpnService.startTimeMillis) / 1000
                    val h = elapsedSec / 3600
                    val m = (elapsedSec % 3600) / 60
                    val s = elapsedSec % 60
                    tvDuration.text = String.format("Duration: %02d:%02d:%02d", h, m, s)

                    val txMb = (TrafficStats.getTotalTxBytes() - baseTxBytes).coerceAtLeast(0) / (1024.0 * 1024.0)
                    val rxMb = (TrafficStats.getTotalRxBytes() - baseRxBytes).coerceAtLeast(0) / (1024.0 * 1024.0)
                    tvTraffic.text = String.format("↑ %.2f MB   ↓ %.2f MB", txMb, rxMb)
                }
                handler.postDelayed(this, 1000)
            }
        })
    }
}
