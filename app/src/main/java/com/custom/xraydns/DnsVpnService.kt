package com.custom.xraydns

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.File

class DnsVpnService : VpnService() {
    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunProcess: Process? = null
    private lateinit var coreManager: CoreManager

    companion object {
        const val ACTION_START = "START_VPN"
        const val ACTION_STOP = "STOP_VPN"
        var isRunning = false
        var startTimeMillis = 0L
        val logBuffer = StringBuilder()
        var onStatusChanged: ((Boolean) -> Unit)? = null
        var onLogUpdated: ((String) -> Unit)? = null

        fun appendLog(msg: String) {
            logBuffer.append(msg).append("\n")
            if (logBuffer.length > 15000) {
                logBuffer.delete(0, 5000)
            }
            onLogUpdated?.invoke(logBuffer.toString())
        }
    }

    override fun onCreate() {
        super.onCreate()
        coreManager = CoreManager(this) { log -> appendLog(log) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }

        val isXrayDns = intent?.getBooleanExtra("isXrayDns", true) ?: true
        val dns = intent?.getStringExtra("dns") ?: "8.8.8.8"
        val ns = intent?.getStringExtra("nameserver") ?: ""
        val pubKey = intent?.getStringExtra("publicKey") ?: ""
        val mtuStr = intent?.getStringExtra("mtu") ?: "1232"
        val xrayJson = intent?.getStringExtra("xrayJson") ?: ""

        startForegroundNotification()
        startVpn(isXrayDns, dns, ns, pubKey, mtuStr, xrayJson)
        return START_STICKY
    }

    private fun startVpn(
        isXrayDns: Boolean,
        dns: String,
        ns: String,
        pubKey: String,
        mtuStr: String,
        xrayJson: String
    ) {
        try {
            val mtu = mtuStr.toIntOrNull() ?: 1232
            coreManager.startCore(isXrayDns, dns, ns, pubKey, mtuStr, xrayJson)

            val builder = Builder()
                .setSession("XrayDNS")
                .setMtu(mtu)
                .addAddress("10.0.0.2", 24)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("8.8.8.8")
                .addDisallowedApplication(packageName)

            vpnInterface = builder.establish()
            val fd = vpnInterface?.fd ?: throw IllegalStateException("Gagal membuat TUN interface")

            val tunBin = File(applicationInfo.nativeLibraryDir, "libtun2socks.so").absolutePath
            val pb = ProcessBuilder(
                tunBin,
                "--device", "fd://$fd",
                "--proxy", "socks5://127.0.0.1:10808",
                "--mtu", mtu.toString(),
                "--loglevel", "warn"
            )
            pb.redirectErrorStream(true)
            val proc = pb.start()
            tunProcess = proc

            Thread {
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> appendLog("[TUN] $line") }
                    }
                } catch (_: Exception) {}
            }.start()

            isRunning = true
            startTimeMillis = System.currentTimeMillis()
            onStatusChanged?.invoke(true)
            appendLog("[VPN] Tunnel terhubung (MTU: $mtu)")
        } catch (e: Exception) {
            appendLog("[ERROR] ${e.message}")
            stopVpn()
        }
    }

    private fun stopVpn() {
        isRunning = false
        tunProcess?.destroy()
        tunProcess = null
        coreManager.stopCore()
        try {
            vpnInterface?.close()
        } catch (_: Exception) {}
        vpnInterface = null
        onStatusChanged?.invoke(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundNotification() {
        val channelId = "xraydns_vpn_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "XrayDNS VPN", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("XrayDNS Aktif")
            .setContentText("Tunneling jaringan berjalan")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .build()
        startForeground(1, notif)
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
