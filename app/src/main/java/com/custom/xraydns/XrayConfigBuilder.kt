package com.custom.xraydns

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

object XrayConfigBuilder {

    fun extractAccountLabel(uriString: String): String {
        val trimmed = uriString.trim()
        return try {
            when {
                trimmed.startsWith("vmess://") -> {
                    val raw = String(Base64.decode(trimmed.removePrefix("vmess://"), Base64.DEFAULT))
                    val j = JSONObject(raw)
                    val ps = j.optString("ps", "")
                    val add = j.optString("add", "VMESS")
                    val net = j.optString("net", "tcp").uppercase()
                    if (ps.isNotBlank()) "$ps ($net)" else "$add ($net)"
                }
                trimmed.startsWith("vless://") -> {
                    val parsed = URI(trimmed)
                    val fragment = parsed.fragment?.let { URLDecoder.decode(it, "UTF-8") } ?: ""
                    val host = parsed.host ?: "VLESS"
                    if (fragment.isNotBlank()) fragment else host
                }
                else -> "Akun Tidak Dikenal"
            }
        } catch (_: Exception) {
            trimmed.take(28)
        }
    }

    fun buildFromUri(uriString: String, useSlowDns: Boolean): String {
        val trimmed = uriString.trim()
        val outbound = when {
            trimmed.startsWith("vmess://") -> parseVmess(trimmed)
            trimmed.startsWith("vless://") -> parseVless(trimmed)
            else -> throw IllegalArgumentException("Format harus vmess:// atau vless://")
        }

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
            put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
        }

        return JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("dns", JSONObject().apply {
                put("servers", JSONArray().put("8.8.8.8").put("1.1.1.1"))
            })
            put("inbounds", JSONArray().put(JSONObject().apply {
                put("tag", "socks-in")
                put("port", 10808)
                put("listen", "127.0.0.1")
                put("protocol", "socks")
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray().put("http").put("tls"))
                })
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
        val path = URLDecoder.decode(params["path"] ?: "/", "UTF-8")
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
                put("tlsSettings", JSONObject().apply {
                    if (sni.isNotBlank()) put("serverName", sni)
                })
            }
            when (net) {
                "ws" -> put("wsSettings", JSONObject().apply {
                    put("path", path)
                    if (host.isNotBlank()) put("host", host)
                })
                "httpupgrade" -> put("httpupgradeSettings", JSONObject().apply {
                    put("path", path)
                    if (host.isNotBlank()) put("host", host)
                })
                "grpc" -> put("grpcSettings", JSONObject().put("serviceName", path))
            }
        }
    }
}
