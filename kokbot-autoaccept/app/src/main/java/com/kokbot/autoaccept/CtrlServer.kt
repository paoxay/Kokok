package com.kokbot.autoaccept

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * มินิ HTTP control server บน 127.0.0.1:8787
 *   GET /status
 *   GET /config?minFare=25000&maxFare=80000&dryRun=1&cooldownMs=6000&maxPerMinute=20
 *   GET /enable?on=1
 *   GET /scan
 *   GET /log?n=50
 */
object CtrlServer {
    private const val PORT = 8787

    @Volatile private var server: ServerSocket? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var svc: AutoAcceptService? = null

    fun start(service: AutoAcceptService) {
        if (server != null) return
        svc = service
        thread = Thread {
            try {
                val s = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"))
                server = s
                LogStore.add("ctrl server listening 127.0.0.1:$PORT")
                while (!s.isClosed) {
                    val c = try { s.accept() } catch (_: Throwable) { break }
                    Thread { handle(c) }.start()
                }
            } catch (t: Throwable) {
                LogStore.add("ctrl server error: ${t.message}")
            }
        }.apply { isDaemon = true; name = "kokbot-ctrl" }
        thread?.start()
    }

    fun stop() {
        try { server?.close() } catch (_: Throwable) {}
        server = null
        thread = null
    }

    private fun handle(c: Socket) {
        try {
            c.use { sock ->
                sock.soTimeout = 4000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val line = reader.readLine() ?: return
                val path = line.split(' ').getOrNull(1) ?: "/"
                val out: OutputStream = sock.getOutputStream()
                val res = route(path)
                val body = res.second.toByteArray(Charsets.UTF_8)
                val resp = "HTTP/1.1 ${res.first} OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                out.write(resp.toByteArray(Charsets.UTF_8))
                out.write(body)
                out.flush()
            }
        } catch (_: Throwable) {
        }
    }

    private fun route(rawPath: String): Pair<Int, String> {
        val idx = rawPath.indexOf('?')
        val path = if (idx >= 0) rawPath.substring(0, idx) else rawPath
        val q = if (idx >= 0) parseQuery(rawPath.substring(idx + 1)) else emptyMap()
        return when {
            path.endsWith("/status") -> 200 to Cfg.statusJson()
            path.endsWith("/log") -> {
                val n = q["n"]?.toIntOrNull() ?: 50
                200 to "{\"log\":\"" + esc(LogStore.tail(n)) + "\"}"
            }
            path.endsWith("/recs") -> {
                val dir = java.io.File(svc?.filesDir ?: java.io.File("/data/local/tmp"), "ui")
                val files = (dir.listFiles() ?: emptyArray()).sortedBy { f -> f.name }.map { f -> f.name }
                200 to ("{" + q2 + "files" + q2 + ":[" + files.joinToString(",") { n -> q2 + n + q2 } + "]}")
            }
            path.endsWith("/rec") -> {
                val name = q["name"] ?: ""
                val f = java.io.File(java.io.File(svc?.filesDir ?: java.io.File("/data/local/tmp"), "ui"), java.io.File(name).name)
                if (f.exists()) 200 to ("{" + q2 + "ui" + q2 + ":" + q2 + esc(f.readText()) + q2 + "}")
                else 404 to ("{" + q2 + "error" + q2 + ":" + q2 + "not found" + q2 + "}")
            }
            path.endsWith("/events") -> {
                val n = (q["n"] ?: "50").toIntOrNull() ?: 50
                200 to ("{" + q2 + "lines" + q2 + ":" + q2 + esc(LogStore.events(n)) + q2 + "}")
            }
            path.endsWith("/dump") -> {
                val d = svc?.dumpTree() ?: "(service not connected)"
                200 to "{\"ui\":\"" + esc(d) + "\"}"
            }
            path.endsWith("/scan") -> {
                svc?.forceScan()
                200 to "{\"scan\":true}"
            }
            path.endsWith("/enable") -> {
                Cfg.enabled = q["on"] != "0"
                LogStore.add("enabled=" + Cfg.enabled)
                200 to Cfg.statusJson()
            }
            path.endsWith("/config") -> {
                q["minFare"]?.toLongOrNull()?.let { Cfg.minFare = it }
                q["maxFare"]?.toLongOrNull()?.let { Cfg.maxFare = it }
                q["cooldownMs"]?.toLongOrNull()?.let { Cfg.cooldownMs = it.coerceIn(200L, 120_000L) }
                q["maxPerMinute"]?.toIntOrNull()?.let { Cfg.maxPerMinute = it.coerceIn(1, 60) }
                q["minPerKm"]?.toLongOrNull()?.let { Cfg.minPerKm = it }
                q["maxDistanceKm"]?.toDoubleOrNull()?.let { Cfg.maxDistanceKm = it }
                q["minKm"]?.toDoubleOrNull()?.let { Cfg.minKm = it }
                q["scanMs"]?.toLongOrNull()?.let { Cfg.scanMs = it.coerceIn(30L, 500L) }
                q["dedupMs"]?.toLongOrNull()?.let { Cfg.dedupMs = it.coerceIn(5_000L, 600_000L) }
                q["popupStuckMs"]?.toLongOrNull()?.let { Cfg.popupStuckMs = it.coerceIn(5_000L, 120_000L) }
                q["backendUrl"]?.let { if (it.isNotBlank()) Cfg.backendUrl = it.trim() }
                q["dryRun"]?.let { Cfg.dryRun = it != "0" }
                q["genericCta"]?.let { Cfg.genericCta = it != "0" }
                q["turbo"]?.let { Cfg.turbo = it != "0" }
                q["zones"]?.let {
                    Cfg.zones = if (it.isBlank()) emptyList()
                    else it.split('|').map { x -> x.trim() }.filter { x -> x.isNotEmpty() }
                }
                q["netBubble"]?.let {
                    val on = it != "0"
                    Cfg.netBubble = on
                    svc?.let { s -> if (on) NetBubble.show(s) else NetBubble.hide() }
                }
                svc?.let { Cfg.save(it) }
                LogStore.add("config updated minFare=" + Cfg.minFare + " dryRun=" + Cfg.dryRun)
                200 to Cfg.statusJson()
            }
            else -> 404 to "{\"error\":\"not found\"}"
        }
    }

    private fun parseQuery(s: String): Map<String, String> {
        val m = HashMap<String, String>()
        for (kv in s.split('&')) {
            val i = kv.indexOf('=')
            if (i > 0) {
                val k = URLDecoder.decode(kv.substring(0, i), "UTF-8")
                val v = URLDecoder.decode(kv.substring(i + 1), "UTF-8")
                m[k] = v
            }
        }
        return m
    }

    private val q2 = Character.toString(34.toChar())

    private fun esc(s: String): String {
        val q = Character.toString(34.toChar())
        val b = Character.toString(92.toChar())
        val nl = Character.toString(10.toChar())
        val tab = Character.toString(9.toChar())
        return s.replace(b, b + b).replace(q, b + q).replace(nl, b + "n").replace(tab, b + "t")
    }
}
