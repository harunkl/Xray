package com.custom.xraydns

import android.content.Intent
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
            .addAddress("10.10.0.1", 24)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")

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

        // Duplikasi FD TUN ke nomor FD rendah (mis. 3..10) & hapus FD_CLOEXEC
        val rawFd = vpnInterface!!.fileDescriptor
        val dupFd = Os.dup(rawFd)
        try {
            val flags = Os.fcntlInt(dupFd, OsConstants.F_GETFD, 0)
            Os.fcntlInt(dupFd, OsConstants.F_SETFD, flags and OsConstants.FD_CLOEXEC.inv())
        } catch (e: Exception) {
            sendLog("[WARN] Gagal clear FD_CLOEXEC: ${e.message}")
        }

        val myPid = android.os.Process.myPid()
        val fdNum = getFdNumber(dupFd)
        sendLog("[TUN] Antarmuka TUN aktif (PID=$myPid, FD=$fdNum). Menghubungkan tun2socks...")

        // 4. Buka kembali /proc/$myPid/fd/$fdNum melalui shell sebelum ProcessBuilder menutup FD tinggi
        // sehingga FD dipetakan ke FD 3 yang tetap terbuka saat exec libtun2socks.so!
        val shellCmd = "exec 3<>/proc/$myPid/fd/$fdNum && exec \"$tun2socksBin\" -d fd://3 -p socks5://127.0.0.1:10808 --mtu 1500 --loglevel info"
        tun2socksProcess = ProcessBuilder("/system/bin/sh", "-c", shellCmd)
            .redirectErrorStream(true)
            .start()
        streamOutputToLog("TUN2SOCKS", tun2socksProcess!!)

        // Tutup duplikat lokal setelah proses anak mengambil alih /proc/$myPid/fd/$fdNum
        Thread {
            Thread.sleep(500)
            try { Os.close(dupFd) } catch (_: Exception) {}
        }.start()
    }

    private fun getFdNumber(fd: java.io.FileDescriptor): Int {
        return try {
            val field = java.io.FileDescriptor::class.java.getDeclaredField("descriptor")
            field.isAccessible = true
            field.getInt(fd)
        } catch (_: Exception) {
            vpnInterface?.fd ?: -1
        }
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
