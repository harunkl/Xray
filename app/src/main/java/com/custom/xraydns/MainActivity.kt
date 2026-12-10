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
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : AppCompatActivity() {
    private var isXrayDnsMode = true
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

        val tabHome = findViewById<TextView>(R.id.tabHome)
        val tabLog = findViewById<TextView>(R.id.tabLog)
        val layoutHome = findViewById<View>(R.id.layoutHome)
        val layoutLog = findViewById<View>(R.id.layoutLog)

        val modeXray = findViewById<TextView>(R.id.modeXray)
        val modeXrayDns = findViewById<TextView>(R.id.modeXrayDns)
        val panelSlowDns = findViewById<View>(R.id.panelSlowDns)

        val etDns = findViewById<EditText>(R.id.etDns)
        val etNameserver = findViewById<EditText>(R.id.etNameserver)
        val etPublicKey = findViewById<EditText>(R.id.etPublicKey)
        val etMtu = findViewById<EditText>(R.id.etMtu)
        val etXrayUri = findViewById<EditText>(R.id.etXrayUri)

        // Muat pengaturan terakhir
        etDns.setText(prefs.getString("dns", "8.8.8.8"))
        etNameserver.setText(prefs.getString("ns", ""))
        etPublicKey.setText(prefs.getString("pubkey", ""))
        etMtu.setText(prefs.getString("mtu", "1232"))
        etXrayUri.setText(prefs.getString("uri", ""))

        // Navigasi Tab HOME / LOG
        tabHome.setOnClickListener {
            layoutHome.visibility = View.VISIBLE
            layoutLog.visibility = View.GONE
            tabHome.setTextColor(Color.WHITE)
            tabLog.setTextColor(Color.parseColor("#8E92A4"))
        }
        tabLog.setOnClickListener {
            layoutHome.visibility = View.GONE
            layoutLog.visibility = View.VISIBLE
            tabLog.setTextColor(Color.WHITE)
            tabHome.setTextColor(Color.parseColor("#8E92A4"))
        }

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
        }
        modeXray.setOnClickListener { isXrayDnsMode = false; updateModeUi() }
        modeXrayDns.setOnClickListener { isXrayDnsMode = true; updateModeUi() }

        // Paste URI dari Clipboard
        findViewById<Button>(R.id.btnPasteAdd).setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cb.primaryClip?.getItemAt(0)?.text?.toString()
            if (!clipText.isNullOrBlank()) {
                etXrayUri.setText(clipText.trim())
            }
        }

        // Ping / Handshake Test ke SOCKS lokal / DNS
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
                saveInputs(prefs, etDns, etNameserver, etPublicKey, etMtu, etXrayUri)
                prepareAndStartVpn()
            }
        }

        // Tombol Reconnect
        findViewById<Button>(R.id.btnReconnect).setOnClickListener {
            saveInputs(prefs, etDns, etNameserver, etPublicKey, etMtu, etXrayUri)
            startService(Intent(this, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP))
            handler.postDelayed({ prepareAndStartVpn() }, 600)
        }

        // Listener Log & Status
        val tvLog = findViewById<TextView>(R.id.tvLogOutput)
        DnsVpnService.onLogUpdated = { fullLog ->
            runOnUiThread { tvLog.text = fullLog }
        }
        DnsVpnService.onStatusChanged = { connected ->
            runOnUiThread { updateConnectionUi(connected) }
        }

        startStatsUpdater()
    }

    private fun saveInputs(
        prefs: android.content.SharedPreferences,
        dns: EditText, ns: EditText, pub: EditText, mtu: EditText, uri: EditText
    ) {
        prefs.edit()
            .putString("dns", dns.text.toString())
            .putString("ns", ns.text.toString())
            .putString("pubkey", pub.text.toString())
            .putString("mtu", mtu.text.toString())
            .putString("uri", uri.text.toString())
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
        val dns = findViewById<EditText>(R.id.etDns).text.toString()
        val ns = findViewById<EditText>(R.id.etNameserver).text.toString()
        val pub = findViewById<EditText>(R.id.etPublicKey).text.toString()
        val mtu = findViewById<EditText>(R.id.etMtu).text.toString()
        val uri = findViewById<EditText>(R.id.etXrayUri).text.toString()

        val xrayJson = try {
            XrayConfigBuilder.buildFromUri(uri, isXrayDnsMode)
        } catch (e: Exception) {
            Toast.makeText(this, "URI Xray tidak valid: ${e.message}", Toast.LENGTH_LONG).show()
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
