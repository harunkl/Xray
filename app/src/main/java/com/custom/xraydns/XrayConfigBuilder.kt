package com.custom.xraydns

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

object XrayConfigBuilder {

    fun buildFromUri(uriString: String, useSlowDns: Boolean): String {
        val trimmed = uriString.trim()
        val outbound = when {
            trimmed.startsWith("vmess://") -> parseVmess(trimmed)
            trimmed.startsWith("vless://") -> parseVless(trimmed)
            else -> throw IllegalArgumentException("Format harus vmess:// atau vless://")
        }

        // Jika mode XrayDNS, teruskan koneksi Xray melalui SOCKS5 lokal dnstt (127.0.0.1:7000)
        val outbounds = JSONArray().apply {
            if (useSlowDns) {
                outbound.put("proxySettings", JSONObject().put("tag", "dnstt-out"))
                put(outbound)
                put(JSONObject().apply {
                    put("tag", "dnstt-out")
                    put("protocol", "socks")
                    put("settings", JSONObject().put("servers", JSONArray().put(
                        JSONObject().put("address", "127.0.0.1").put("port", 7000)
                    )))
                })
            } else {
                put(outbound)
            }
        }

        return JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("inbounds", JSONArray().put(JSONObject().apply {
                put("tag", "socks-in")
                put("port", 10808)
                put("listen", "127.0.0.1")
                put("protocol", "socks")
                put("settings", JSONObject().put("udp", true))
            }))
            put("outbounds", outbounds)
        }.toString(2)
    }

    private fun parseVmess(uri: String): JSONObject {
        val raw = String(Base64.decode(uri.removePrefix("vmess://"), Base64.DEFAULT))
        val j = JSONObject(raw)
        val net = j.optString("net", "tcp")
        val tls = j.optString("tls", "")
        val host = j.optString("host", "")
        val path = j.optString("path", "/")
        val sni = j.optString("sni", host)

        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vmess")
            put("settings", JSONObject().put("vnext", JSONArray().put(JSONObject().apply {
                put("address", j.getString("add"))
                put("port", j.getInt("port"))
                put("users", JSONArray().put(JSONObject().apply {
                    put("id", j.getString("id"))
                    put("alterId", j.optInt("aid", 0))
                    put("security", j.optString("scy", "auto"))
                }))
            })))
            put("streamSettings", buildStreamSettings(net, tls, sni, host, path))
        }
    }

    private fun parseVless(uri: String): JSONObject {
        val parsed = URI(uri)
        val params = parsed.query?.split("&")?.associate {
            val parts = it.split("=", limit = 2)
            parts[0] to (parts.getOrNull(1) ?: "")
        } ?: emptyMap()

        val net = params["type"] ?: "tcp"
        val security = params["security"] ?: "none"
        val host = params["host"] ?: ""
        val path = java.net.URLDecoder.decode(params["path"] ?: "/", "UTF-8")
        val sni = params["sni"] ?: host

        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vless")
            put("settings", JSONObject().put("vnext", JSONArray().put(JSONObject().apply {
                put("address", parsed.host)
                put("port", parsed.port)
                put("users", JSONArray().put(JSONObject().apply {
                    put("id", parsed.userInfo)
                    put("encryption", "none")
                }))
            })))
            put("streamSettings", buildStreamSettings(net, security, sni, host, path))
        }
    }

    private fun buildStreamSettings(net: String, tls: String, sni: String, host: String, path: String): JSONObject {
        return JSONObject().apply {
            put("network", net)
            if (tls == "tls") {
                put("security", "tls")
                put("tlsSettings", JSONObject().put("serverName", sni).put("allowInsecure", true))
            }
            when (net) {
                "ws" -> put("wsSettings", JSONObject().put("path", path).put("headers", JSONObject().put("Host", host)))
                "httpupgrade" -> put("httpupgradeSettings", JSONObject().put("path", path).put("host", host))
                "grpc" -> put("grpcSettings", JSONObject().put("serviceName", path))
            }
        }
    }
}
