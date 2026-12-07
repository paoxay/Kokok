package com.kokbot.autoaccept

import android.content.Context
import android.provider.Settings
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * ลูกค้า API ของ "บอทเดิม" (KOKOK Bot Login Server) — สัญญาจริงจาก bot-server/app.py
 *
 * POST /api/login   header: X-Bot-Version (YYYY.MM.DD), X-Bot-Product: kokok
 *                   body: {username, password, device_id, app:"kokok"}
 *                   → {token, expires_in:604800, user_expires_at:"forever", role,
 *                      features, product, config{min_bot_version, bid_delay, ...}}
 *                   error: device_not_approved / expired(เวอร์ชั่นเก่า) / wrong_app
 *
 * GET  /api/check    header: Authorization: Bearer <token>, X-Bot-Version, X-Bot-Product
 *                   → {valid, expires_at, username, role, features, config{...}}
 */
object Backend {

    private const val UA = "KokBot/1.0"
    const val DEFAULT_VERSION = "2026.10.21"
    private const val PRODUCT = "kokok"

    fun version(): String =
        if (Cfg.botVersion.isBlank()) DEFAULT_VERSION else Cfg.botVersion

    /** device_id = ANDROID_ID (16 hex) — ต้องตรงกับที่อนุมัติในหลังบ้าน 1 เครื่อง/1 บัญชี */
    fun deviceId(ctx: Context?): String {
        if (Cfg.backendDeviceId.isNotBlank()) return Cfg.backendDeviceId
        var id = ""
        try {
            if (ctx != null) {
                id = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
            }
        } catch (_: Throwable) {
        }
        if (id.isBlank()) {
            val seed = (android.os.Build.SERIAL ?: "") + "|" + (android.os.Build.MODEL ?: "") + "|" + (android.os.Build.FINGERPRINT ?: "")
            id = String.format("%016x", seed.hashCode().toLong() and 0xFFFFFFFFFFFFL)
        }
        Cfg.backendDeviceId = id
        if (ctx != null) Cfg.save(ctx)
        return id
    }

    fun login(ctx: Context?, onDone: (Boolean, String) -> Unit) {
        val url = Cfg.backendUrl.trimEnd('/') + "/api/login"
        val ver = version()
        val dev = deviceId(ctx)
        val body = JSONObject()
        body.put("username", Cfg.backendUser)
        body.put("password", Cfg.backendPass)
        body.put("device_id", dev)
        body.put("app", PRODUCT)
        Thread {
            val res = postJson(url, body.toString(), ver)
            var ok = false
            var msg: String
            if (res.first in 200..299) {
                try {
                    val j = JSONObject(res.second)
                    val t = j.optString("token", "")
                    if (t.isNotEmpty()) {
                        Cfg.backendToken = t
                        Cfg.backendRole = j.optString("role", "")
                        Cfg.backendFeatures = j.optString("features", "")
                        val expIn = j.optLong("expires_in", 0L)
                        val uExp = j.optString("user_expires_at", "")
                        Cfg.backendExpiresAt = if (uExp.isNotEmpty()) uExp else if (expIn > 0) (expIn / 86400).toString() + " วัน" else ""
                        applyServerConfig(j)
                        ok = true
                        msg = "เข้าสู่ระบบแล้ว · อายุ: " + (if (Cfg.backendExpiresAt.isBlank()) "?" else Cfg.backendExpiresAt)
                        if (Cfg.backendFeatures.isNotBlank()) msg += " · " + Cfg.backendFeatures
                    } else {
                        msg = errText(j, "ไม่พบ token ในคำตอบ")
                    }
                } catch (e: Throwable) {
                    msg = "อ่านคำตอบไม่ได้: " + res.second.take(120)
                }
            } else {
                msg = mapError(res.second, res.first, dev)
            }
            Cfg.backendMsg = msg
            if (ctx != null) Cfg.save(ctx)
            onDone(ok, msg)
        }.start()
    }

    fun check(ctx: Context?, onDone: (Boolean, String) -> Unit) {
        if (Cfg.backendToken.isBlank()) {
            onDone(false, "ยังไม่ได้เข้าสู่ระบบ")
            return
        }
        val url = Cfg.backendUrl.trimEnd('/') + "/api/check"
        val ver = version()
        Thread {
            val res = getJson(url, ver)
            var ok = false
            var msg: String
            try {
                val j = JSONObject(res.second)
                val valid = j.optBoolean("valid", false)
                if (valid) {
                    ok = true
                    Cfg.backendRole = j.optString("role", Cfg.backendRole)
                    Cfg.backendFeatures = j.optString("features", Cfg.backendFeatures)
                    val ea = j.optString("expires_at", "")
                    if (ea.isNotEmpty()) Cfg.backendExpiresAt = ea
                    applyServerConfig(j)
                    msg = "ใช้งานได้ · อายุ: " + (if (Cfg.backendExpiresAt.isBlank()) "?" else Cfg.backendExpiresAt)
                    if (Cfg.backendFeatures.isNotBlank()) msg += " · " + Cfg.backendFeatures
                } else {
                    msg = humanError(j, res.first)
                }
            } catch (_: Throwable) {
                msg = "HTTP " + res.first + " · " + res.second.take(100)
            }
            Cfg.backendMsg = msg
            if (ctx != null) Cfg.save(ctx)
            onDone(ok, msg)
        }.start()
    }

    /**
     * ตรวจสิทธิ์แบบเข้มสำหรับ service gate:
     * - token ว่าง           → onVerdict(false)
     * - server ตอบ valid:true → onVerdict(true)  (+ อัปเดต role/features/config ตามปกติ)
     * - server ตอบ valid:false→ ล้าง token + onVerdict(false) (บังคับล็อกอินใหม่)
     * - network/parse error   → ไม่เรียก onVerdict (ออฟไลน์ชั่วคราว ยังใช้งานต่อได้)
     */
    fun revalidate(ctx: Context?, onVerdict: (Boolean) -> Unit) {
        if (Cfg.backendToken.isBlank()) {
            onVerdict(false)
            return
        }
        val url = Cfg.backendUrl.trimEnd('/') + "/api/check"
        val ver = version()
        Thread {
            val res = getJson(url, ver)
            var verdict: Boolean? = null
            try {
                val j = JSONObject(res.second)
                if (j.optBoolean("valid", false)) {
                    Cfg.backendRole = j.optString("role", Cfg.backendRole)
                    Cfg.backendFeatures = j.optString("features", Cfg.backendFeatures)
                    val ea = j.optString("expires_at", "")
                    if (ea.isNotEmpty()) Cfg.backendExpiresAt = ea
                    applyServerConfig(j)
                    Cfg.backendMsg = "ใช้งานได้ · อายุ: " + (if (Cfg.backendExpiresAt.isBlank()) "?" else Cfg.backendExpiresAt)
                    verdict = true
                } else {
                    Cfg.backendToken = ""
                    // ข้อความไทยชัดเจน เช่น "⛔ บัญชีหมดอายุแล้ว — กรุณาติดต่อแอดมินเพื่อต่ออายุ"
                    // ขึ้นบนหน้าล็อกอินทันทีที่ถูกเด้ง ผู้ใช้รู้สาเหตุเลย
                    Cfg.backendMsg = humanError(j, res.first)
                    verdict = false
                }
            } catch (_: Throwable) {
                // ออฟไลน์/ตอบไม่เป็น JSON — คงสถานะเดิมไว้ รอรอบถัดไป
            }
            if (ctx != null) Cfg.save(ctx)
            val v = verdict
            if (v != null) onVerdict(v)
        }.start()
    }

    /** ดึงค่าจริงจาก config ของเซิร์ฟเวอร์: min_bot_version / bid_delay(ล็อก) / shield */
    private fun applyServerConfig(j: JSONObject) {
        val cfg = j.optJSONObject("config") ?: return
        val mv = cfg.optString("min_bot_version", "")
        if (mv.isNotEmpty() && compareVer(mv, Cfg.botVersion) > 0) Cfg.botVersion = mv
        val bd = cfg.optLong("bid_delay", -1L)
        val locked = cfg.optBoolean("bid_delay_locked", false)
        Cfg.serverBidDelay = if (bd >= 0) bd else Cfg.serverBidDelay
        Cfg.serverBidDelayLocked = locked
        // หมายเหตุ: บอทโหมด accessibility นี้กด ເອີ້ນລົດทันทีเสมอ (owner fix 0ms)
        // จึงไม่นำ bid_delay ของเซิร์ฟเวอร์มาใช้เป็นการหน่วงอีกต่อไป
        Cfg.serverShield = cfg.optBoolean("blacklist_shield", false)
        Cfg.serverAnnounce = cfg.optString("announce", Cfg.serverAnnounce)
    }

    fun compareVer(a: String, b: String): Int {
        fun parts(s: String) = s.split('.').map { it.trim().toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        val n = maxOf(x.size, y.size)
        for (i in 0 until n) {
            val p = if (i < x.size) x[i] else 0
            val q = if (i < y.size) y[i] else 0
            if (p != q) return if (p > q) 1 else -1
        }
        return 0
    }

    private fun errText(j: JSONObject, def: String): String {
        for (k in listOf("message", "error", "msg", "detail")) {
            val v = j.optString(k, "")
            if (v.isNotEmpty()) return v
        }
        return def
    }

    /**
     * แปล error ของเซิร์ฟเวอร์เป็นข้อความไทยที่ผู้ใช้เข้าใจทันที
     * หมายเหตุ: เซิร์ฟเวอร์ใช้ error "expired" 2 กรณี — แยกด้วย message
     *   "Account expired" = บัญชีหมดอายุ / "เวอร์ชั่นแอพเก่าเกินไป..." = แอพต้องอัปเดต
     */
    private fun humanError(j: JSONObject, code: Int): String {
        val err = j.optString("error", "")
        val m = j.optString("message", "")
        return when {
            err == "expired" && (m.contains("Account expired") || m.contains("หมดอายุ")) ->
                "⛔ บัญชีหมดอายุแล้ว — กรุณาติดต่อแอดมินเพื่อต่ออายุ"
            err == "expired" ->
                "⬆️ แอพเวอร์ชั่นเก่าเกินไป — กรุณาอัปเดตแอพบอทก่อนใช้งาน"
            err == "Account disabled" ->
                "⛔ บัญชีถูกปิดการใช้งาน — กรุณาติดต่อแอดมิน"
            err == "device_not_approved" ->
                "📱 ເຄື່ອງໃໝ່ລໍຖ້າການອະນຸມັດ — ກະລຸນາແຈ້ງແອດມິນ"
            err == "wrong_app" ->
                m.ifEmpty { "บัญชีนี้ใช้กับแอพบอทอื่นเท่านั้น" }
            else -> if (m.isNotEmpty()) "ผิดพลาด (HTTP $code): $m"
            else if (err.isNotEmpty()) "ผิดพลาด (HTTP $code): $err"
            else "ผิดพลาด (HTTP $code)"
        }
    }

    private fun mapError(body: String, code: Int, dev: String): String {
        return try {
            humanError(JSONObject(body), code)
        } catch (_: Throwable) {
            "ເຊື່ອມຕໍ່ບໍ່ສຳເລັດ — ກະລຸນາກວດອິນເຕີເນັດ ແລະ ລອງໃໝ່"
        }
    }

    private fun postJson(u: String, payload: String, ver: String): Pair<Int, String> {
        return try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("X-Bot-Version", ver)
            c.setRequestProperty("X-Bot-Product", PRODUCT)
            c.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            readPair(c)
        } catch (e: Throwable) {
            Pair(-1, e.message ?: "network error")
        }
    }

    private fun getJson(u: String, ver: String): Pair<Int, String> {
        return try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.requestMethod = "GET"
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("X-Bot-Version", ver)
            c.setRequestProperty("X-Bot-Product", PRODUCT)
            if (Cfg.backendToken.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer " + Cfg.backendToken)
            readPair(c)
        } catch (e: Throwable) {
            Pair(-1, e.message ?: "network error")
        }
    }

    private fun readPair(c: HttpURLConnection): Pair<Int, String> {
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        return Pair(code, stream?.bufferedReader()?.use(BufferedReader::readText) ?: "")
    }
}
