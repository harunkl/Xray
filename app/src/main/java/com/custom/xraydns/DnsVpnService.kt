package com.custom.xraydns

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.File

class DnsVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var xrayProcess: Process? = null
    private var tun2socksProcess: Process? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        startVpn()
        return START_STICKY
    }

    private fun startVpn() {
        stopVpn()

        val nativeDir = applicationInfo.nativeLibraryDir
        val xrayBin = File(nativeDir, "libxray.so").absolutePath
        val tun2socksBin = File(nativeDir, "libtun2socks.so").absolutePath
        val configFile = File(filesDir, "xray_config.json")

        if (!configFile.exists()) return

        // 1. Jalankan core Xray menggunakan file xray_config.json dari Editor JSON
        xrayProcess = ProcessBuilder(xrayBin, "run", "-c", configFile.absolutePath)
            .redirectErrorStream(true)
            .start()

        // 2. Bangun antarmuka TUN & kecualikan aplikasi ini sendiri agar tidak loop
        val builder = Builder()
            .setSession("XrayDNS")
            .setMtu(1500)
            .addAddress("10.0.0.2", 24)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        vpnInterface = builder.establish() ?: return
        val fd = vpnInterface!!.fd

        // 3. Hubungkan TUN FD ke SOCKS5 lokal Xray (127.0.0.1:10808)
        tun2socksProcess = ProcessBuilder(
            tun2socksBin,
            "-device", "fd://$fd",
            "-proxy", "socks5://127.0.0.1:10808",
            "-loglevel", "warning"
        ).redirectErrorStream(true).start()
    }

    private fun stopVpn() {
        try { tun2socksProcess?.destroy() } catch (_: Exception) {}
        try { xrayProcess?.destroy() } catch (_: Exception) {}
        try { vpnInterface?.close() } catch (_: Exception) {}
        tun2socksProcess = null
        xrayProcess = null
        vpnInterface = null
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
