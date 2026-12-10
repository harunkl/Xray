package com.custom.xraydns

import android.content.Context
import java.io.File

class CoreManager(private val context: Context, private val onLog: (String) -> Unit) {
    private var dnsttProcess: Process? = null
    private var xrayProcess: Process? = null

    private val nativeDir: String
        get() = context.applicationInfo.nativeLibraryDir

    fun startCore(
        isXrayDnsMode: Boolean,
        dnsResolver: String,
        nameserver: String,
        publicKey: String,
        mtu: String,
        xrayConfigJson: String
    ) {
        stopCore()

        // Simpan config.json Xray ke internal filesDir
        val configFile = File(context.filesDir, "xray_config.json")
        configFile.writeText(xrayConfigJson)

        // 1. Jika mode XrayDNS aktif, jalankan dnstt-client di port lokal 7000
        if (isXrayDnsMode) {
            val dnsttBin = File(nativeDir, "libdnstt.so").absolutePath
            val cmdDnstt = listOf(
                dnsttBin,
                "-udp", "$dnsResolver:53",
                "-pubkey", publicKey.trim(),
                nameserver.trim(),
                "127.0.0.1:7000"
            )
            onLog("[DNSTT] Starting tunnel via $dnsResolver -> $nameserver")
            dnsttProcess = startProcess(cmdDnstt, "DNSTT")
            Thread.sleep(500) // Beri jeda singkat agar port 7000 siap
        }

        // 2. Jalankan Xray-core
        val xrayBin = File(nativeDir, "libxray.so").absolutePath
        val cmdXray = listOf(xrayBin, "run", "-c", configFile.absolutePath)
        onLog("[XRAY] Starting Xray-core...")
        xrayProcess = startProcess(cmdXray, "XRAY")
    }

    private fun startProcess(command: List<String>, tag: String): Process {
        val pb = ProcessBuilder(command)
        pb.redirectErrorStream(true)
        val process = pb.start()

        Thread {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> onLog("[$tag] $line") }
                }
            } catch (_: Exception) {}
        }.start()

        return process
    }

    fun stopCore() {
        xrayProcess?.destroy()
        xrayProcess = null
        dnsttProcess?.destroy()
        dnsttProcess = null
        onLog("[SYSTEM] Core stopped.")
    }
}
