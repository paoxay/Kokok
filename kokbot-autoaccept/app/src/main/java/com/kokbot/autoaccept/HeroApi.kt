package com.kokbot.autoaccept

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * ไคลเอนต์ API จริงของแอป Kokok Hero (api.kkmove.laosmartmobility.com/hero/v3.2)
 *
 * ข้อเท็จจริงจาก black-box (ยืนยันแล้ว):
 *  - POST /auth/signin  -> ต้องมี header X-Firebase-AppCheck (ถ้าไม่มี = APP_INTEGRITY_TOKEN_MISSING,
 *                          ถ้ามีแต่ปลอม = APP_INTEGRITY_CHECK_FAILED) จึงล็อกอินเองไม่ได้ถ้าไม่มี token ของจริง
 *  - GET  /accounts/profile, /transports/...  -> ไม่บังคับ App Check ตรวจแค่ Authorization: Bearer
 *  => ใช้ Bearer token ที่ดักได้จากแอปจริง (หรือได้จาก signin ที่มี App Check token ของจริง)
 *     แล้วเรียก endpoint งานทั้งหมดได้เหมือนแอปเดิม
 *
 * header fingerprint เดิม (จาก smali ของบอทเก่า HttpClient.smali):
 *   User-Agent: okhttp/4.12.0
 *   Accept: application/json, text/plain, * (all)
 *   Content-Type: application/json
 */
object HeroApi {
    const val BASE = "https://api.kkmove.laosmartmobility.com/hero/v3.2"

    data class Res(val code: Int, val body: String) {
        val ok: Boolean get() = code in 200..299
    }

    private fun open(path: String, method: String): HttpURLConnection {
        val c = URL(if (path.startsWith("http")) path else BASE + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", "okhttp/4.12.0")
        c.setRequestProperty("Accept", "application/json, text/plain, */*")
        if (Cfg.heroToken.isNotBlank()) c.setRequestProperty("Authorization", "Bearer " + Cfg.heroToken.trim())
        return c
    }

    fun call(path: String, method: String = "GET", body: String? = null): Res {
        val c = try { open(path, method) } catch (e: Exception) { return Res(-1, e.message ?: "url error") }
        return try {
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val raw = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            Res(code, raw)
        } catch (e: Exception) {
            Res(-1, e.message ?: "io error")
        } finally {
            try { c.disconnect() } catch (_: Exception) {}
        }
    }

    /** โปรไฟล์คนขับ: 200 = token ใช้ได้ */
    fun profile(): Res = call("/accounts/profile")

    /** งานที่เปิดอยู่ nearby (annotations=distance ให้มีระยะทาง) */
    fun transports(): Res = call("/transports?annotations=distance")

    /** ยิงบิด: POST /transports/{tid}/bids  body {price, pickup{x,y,heading}} */
    fun bid(tid: String, price: Long, x: Double, y: Double, heading: Double): Res =
        call("/transports/" + tid + "/bids", "POST",
            "{\"price\":" + price + ",\"pickup\":{\"x\":" + x + ",\"y\":" + y + ",\"heading\":" + heading + "}}")

    /** ออนไลน์ / ออฟไลน์ */
    fun setOnline(on: Boolean): Res = call(if (on) "/accounts/on" else "/accounts/off", "POST", "{}")

    fun driverName(r: Res): String = try {
        val o = JSONObject(r.body)
        val d = o.optJSONObject("data") ?: o
        (d.optString("firstName", "") + " " + d.optString("lastName", "")).trim()
    } catch (e: Exception) { "" }

    /** ตัวอย่างข้อมูลงานแรก (title/ราคา) ไว้โชว์ผลตรวจ */
    fun firstTransportBrief(r: Res): String {
        return try {
            val o = JSONObject(r.body)
            val arr = o.optJSONArray("data") ?: o.optJSONArray("transports")
            if (arr == null) "ไม่มีรายการ"
            else if (arr.length() == 0) "ไม่มีงานตอนนี้"
            else {
                val t = arr.getJSONObject(0)
                "งาน: " + t.optString("tid", t.optString("_id", "?")) + " | " + t.optString("price", "?")
            }
        } catch (e: Exception) { "parse error" }
    }
}
