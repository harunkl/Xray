package com.custom.xraydns

import android.content.Intent
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class DnsVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var dnsttProcess: Process? = null
    private var xrayProcess: Process? = null
    private var tun2socksProcess: Process? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            sendLog("[VPN] Menghentikan layanan...")
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        val mode = intent?.getStringExtra("MODE") ?: "XRAY"
        val resolver = intent?.getStringExtra("DNS_RESOLVER") ?: "8.8.8.8:53"
        val domain = intent?.getStringExtra("DNS_DOMAIN") ?: ""
        val pubkey = intent?.getStringExtra("DNS_PUBKEY") ?: ""

        startVpn(mode, resolver, domain, pubkey)
        return START_STICKY
    }

    private fun startVpn(mode: String, resolver: String, domain: String, pubkey: String) {
        stopVpn()

        val nativeDir = applicationInfo.nativeLibraryDir
        val dnsttBin = File(nativeDir, "libdnstt.so").absolutePath
        val xrayBin = File(nativeDir, "libxray.so").absolutePath
        val tun2socksBin = File(nativeDir, "libtun2socks.so").absolutePath
        val configFile = File(filesDir, "xray_config.json")

        if (!configFile.exists()) {
            sendLog("[ERROR] File xray_config.json tidak ditemukan!")
            return
        }

        // 1. Mode XRAYDNS: Jalankan DNSTT client di port 127.0.0.1:7000
        if (mode == "XRAYDNS") {
            if (domain.isEmpty() || pubkey.isEmpty()) {
                sendLog("[ERROR] Nameserver Domain & Public Key wajib diisi di mode XrayDNS!")
                return
            }
            sendLog("[DNSTT] Menjalankan tunnel DNS ke $resolver ($domain)...")
            dnsttProcess = ProcessBuilder(
                dnsttBin,
                "-udp", resolver,
                "-pubkey", pubkey,
                domain,
                "127.0.0.1:7000"
            ).redirectErrorStream(true).start()
            streamOutputToLog("DNSTT", dnsttProcess!!)
            Thread.sleep(600)
        }

        // 2. Jalankan Xray Core
        sendLog("[XRAY] Memulai Xray-core...")
        xrayProcess = ProcessBuilder(xrayBin, "run", "-c", configFile.absolutePath)
            .redirectErrorStream(true)
            .start()
        streamOutputToLog("XRAY", xrayProcess!!)

        Thread.sleep(300)

        // 3. Bangun antarmuka VPN TUN
        val builder = Builder()
            .setSession("XrayDNS")
            .setMtu(1500)
            .addAddress("198.18.0.1", 15)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")

        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: Exception) {
            sendLog("[WARN] Gagal exclude package: ${e.message}")
        }

        vpnInterface = builder.establish()
        if (vpnInterface == null) {
            sendLog("[ERROR] Gagal membuat antarmuka TUN VPN.")
            return
        }

        // Hapus flag FD_CLOEXEC pada FileDescriptor TUN agar tidak ditutup otomatis oleh Android saat execve()
        val rawFd = vpnInterface!!.fileDescriptor
        try {
            val flags = Os.fcntlInt(rawFd, OsConstants.F_GETFD, 0)
            Os.fcntlInt(rawFd, OsConstants.F_SETFD, flags and OsConstants.FD_CLOEXEC.inv())
        } catch (e: Exception) {
            sendLog("[WARN] Gagal clear FD_CLOEXEC: ${e.message}")
        }

        val fd = vpnInterface!!.fd
        sendLog("[TUN] Antarmuka TUN aktif (FD=$fd). Menghubungkan tun2socks...")

        // 4. Jalankan xjasonlyu/tun2socks (FD tetap terbuka karena FD_CLOEXEC telah dicabut)
        tun2socksProcess = ProcessBuilder(
            tun2socksBin,
            "-d", "fd://$fd",
            "-p", "socks5://127.0.0.1:10808",
            "--mtu", "1500",
            "--loglevel", "info"
        ).redirectErrorStream(true).start()
        streamOutputToLog("TUN2SOCKS", tun2socksProcess!!)
    }

    private fun streamOutputToLog(tag: String, process: Process) {
        Thread {
            try {
                val reader = BufferedReader(InputStreamReader(process.inputStream))
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    sendLog("[$tag] $line")
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun sendLog(message: String) {
        val intent = Intent("com.custom.xraydns.LOG").apply {
            setPackage(packageName)
            putExtra("msg", message)
        }
        sendBroadcast(intent)
    }

    private fun stopVpn() {
        try { tun2socksProcess?.destroy() } catch (_: Exception) {}
        try { xrayProcess?.destroy() } catch (_: Exception) {}
        try { dnsttProcess?.destroy() } catch (_: Exception) {}
        try { vpnInterface?.close() } catch (_: Exception) {}
        tun2socksProcess = null
        xrayProcess = null
        dnsttProcess = null
        vpnInterface = null
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
