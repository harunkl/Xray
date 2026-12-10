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

        val configFile = File(context.filesDir, "xray_config.json")
        configFile.writeText(xrayConfigJson)

        if (isXrayDnsMode) {
            val cleanDns = dnsResolver.trim().ifEmpty { "8.8.8.8" }
            val cleanNs = nameserver.trim()
            val cleanPub = publicKey.trim()

            if (cleanNs.isEmpty() || cleanPub.isEmpty()) {
                throw IllegalArgumentException("Nameserver dan PublicKey wajib diisi pada mode XrayDNS")
            }

            val dnsttBin = File(nativeDir, "libdnstt.so").absolutePath
            val cmdDnstt = listOf(
                dnsttBin,
                "-udp", "$cleanDns:53",
                "-pubkey", cleanPub,
                cleanNs,
                "127.0.0.1:7000"
            )
            onLog("[SLOWDNS] Menjalankan DNSTT via $cleanDns -> $cleanNs")
            dnsttProcess = startProcess(cmdDnstt, "SLOWDNS")
            Thread.sleep(600)
        } else {
            onLog("[MODE] Mode Xray langsung aktif (SlowDNS dinonaktifkan)")
        }

        val xrayBin = File(nativeDir, "libxray.so").absolutePath
        val cmdXray = listOf(xrayBin, "run", "-c", configFile.absolutePath)
        onLog("[XRAY] Menjalankan Xray-core...")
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
        onLog("[SYSTEM] Core berhenti.")
    }
}
