package com.kokbot.autoaccept

import android.content.Context

object Cfg {
    const val TARGET_PKG = "com.coconutsilo.kokkokexpress.driver"
    private const val PREF = "kokbot_cfg"

    @Volatile var enabled: Boolean = true
    @Volatile var dryRun: Boolean = false
    @Volatile var minFare: Long = 0L
    @Volatile var maxFare: Long = Long.MAX_VALUE
    @Volatile var cooldownMs: Long = 8_000L
    @Volatile var maxPerMinute: Int = 25
    @Volatile var clickJitterMs: Int = 90
    /** ถ้าไม่ว่าง การ์ดต้องมีข้อความอย่างน้อย 1 คำจากลิสต์นี้ (กรองโซน/ประเภทงาน) */
    @Volatile var zones: List<String> = emptyList()
    /** ราคาต่อ กม. ขั้นต่ำ (0 = ไม่กรอง) */
    @Volatile var minPerKm: Long = 0L
    /** ระยะทางสูงสุด กม. (0 = ไม่กรอง) */
    @Volatile var maxDistanceKm: Double = 0.0
    /** บันทึก UI tree อัตโนมัติเมื่อหน้าจอเปลี่ยน (ไว้ calibrate) */
    @Volatile var record: Boolean = true
    /** ใช้ปุ่ม CTA ทั่วไปแทน keyword (เฉพาะเมื่อไม่พบ keyword) */
    @Volatile var genericCta: Boolean = false
    /** ใช้ CTA ของชีตยืนยัน (ເອີ້ນລົດ) เป็นปุ่มยืนยันด้วย */
    @Volatile var confirmCta: Boolean = false
    /** ระยะทางขั้นต่ำ (กม.) ของออเดอร์ที่จะรับ (0 = ไม่กรอง) */
    @Volatile var minKm: Double = 0.0
    /** หน่วงก่อนกด CTA ยืนยัน (ເອີ້ນລົດ) หน่วย ms */
    @Volatile var ctaDelayMs: Long = 0L
    // ---- บอทเดิม / backend API ----
    @Volatile var backendUrl: String = "http://108.160.136.11:5050"
    @Volatile var backendUser: String = ""
    @Volatile var backendPass: String = ""
    @Volatile var backendToken: String = ""
    @Volatile var backendMsg: String = ""
    @Volatile var backendDeviceId: String = ""
    @Volatile var backendExpiresAt: String = ""
    @Volatile var backendRole: String = ""
    @Volatile var backendFeatures: String = ""
    /** เวอร์ชันที่ส่งใน header X-Bot-Version (อัปเดตจาก config.min_bot_version) */
    @Volatile var botVersion: String = "2026.10.21"
    @Volatile var serverBidDelay: Long = 0L
    @Volatile var serverBidDelayLocked: Boolean = false
    @Volatile var serverShield: Boolean = false
    @Volatile var serverAnnounce: String = ""
    // ---- Hero API จริง (เหมือนแอพเดิม) ----
    /** Bearer token ที่ดักจากแอพ Kokok Hero (ใช้ได้เพราะ endpoint ข้อมูลไม่บังคับ App Check) */
    @Volatile var heroToken: String = ""
    @Volatile var heroName: String = ""
    @Volatile var heroLastCheck: String = ""
    @Volatile var acceptKeywords: List<String> = listOf(
        "ຮັບວຽກ", "ຮັບອໍເດີ",
        "ຕົກລົງ", "ຍອມຮັບ",
        "ຮັບວຽກ", "ຮັບ", "ຕົກລົງ", "ຢືນຢັນ", "ເລືອກ", "Accept", "ACCEPT", "OK", "Confirm", "Take"
    )

    fun init(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        enabled = sp.getBoolean("enabled", true)
        dryRun = sp.getBoolean("dryRun", false)
        minFare = sp.getLong("minFare", 0L)
        maxFare = sp.getLong("maxFare", Long.MAX_VALUE)
        cooldownMs = sp.getLong("cooldownMs", 8_000L)
        maxPerMinute = sp.getInt("maxPerMinute", 25)
        clickJitterMs = sp.getInt("clickJitter", 90)
        val z = sp.getString("zones", null)
        if (z != null) zones = z.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        minPerKm = sp.getLong("minPerKm", 0L)
        record = sp.getBoolean("record", true)
        genericCta = sp.getBoolean("genericCta", false)
        confirmCta = sp.getBoolean("confirmCta", false)
        maxDistanceKm = sp.getString("maxDist", "0")?.toDoubleOrNull() ?: 0.0
        minKm = sp.getString("minKm", "0")?.toDoubleOrNull() ?: 0.0
        ctaDelayMs = sp.getLong("ctaDelayMs", 0L)
        backendUrl = sp.getString("backendUrl", "http://108.160.136.11:5050") ?: "http://108.160.136.11:5050"
        backendUser = sp.getString("backendUser", "") ?: ""
        backendPass = sp.getString("backendPass", "") ?: ""
        backendToken = sp.getString("backendToken", "") ?: ""
        backendMsg = sp.getString("backendMsg", "") ?: ""
        backendDeviceId = sp.getString("backendDeviceId", "") ?: ""
        backendExpiresAt = sp.getString("backendExpiresAt", "") ?: ""
        backendRole = sp.getString("backendRole", "") ?: ""
        backendFeatures = sp.getString("backendFeatures", "") ?: ""
        botVersion = sp.getString("botVersion", "2026.10.21") ?: "2026.10.21"
        serverBidDelay = sp.getLong("serverBidDelay", 0L)
        serverBidDelayLocked = sp.getBoolean("serverBidDelayLocked", false)
        serverShield = sp.getBoolean("serverShield", false)
        serverAnnounce = sp.getString("serverAnnounce", "") ?: ""
        heroToken = sp.getString("heroToken", "") ?: ""
        heroName = sp.getString("heroName", "") ?: ""
        heroLastCheck = sp.getString("heroLastCheck", "") ?: ""
        val kw = sp.getString("keywords", null)
        if (!kw.isNullOrBlank()) acceptKeywords = kw.split('|').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled)
            .putBoolean("dryRun", dryRun)
            .putLong("minFare", minFare)
            .putLong("maxFare", maxFare)
            .putLong("cooldownMs", cooldownMs)
            .putInt("maxPerMinute", maxPerMinute)
            .putInt("clickJitter", clickJitterMs)
            .putString("zones", zones.joinToString("|"))
            .putLong("minPerKm", minPerKm)
            .putBoolean("record", record)
            .putBoolean("genericCta", genericCta)
            .putBoolean("confirmCta", confirmCta)
            .putString("maxDist", maxDistanceKm.toString())
            .putString("minKm", minKm.toString())
            .putLong("ctaDelayMs", ctaDelayMs)
            .putString("backendUrl", backendUrl)
            .putString("backendUser", backendUser)
            .putString("backendPass", backendPass)
            .putString("backendToken", backendToken)
            .putString("backendMsg", backendMsg)
            .putString("backendDeviceId", backendDeviceId)
            .putString("backendExpiresAt", backendExpiresAt)
            .putString("backendRole", backendRole)
            .putString("backendFeatures", backendFeatures)
            .putString("botVersion", botVersion)
            .putLong("serverBidDelay", serverBidDelay)
            .putBoolean("serverBidDelayLocked", serverBidDelayLocked)
            .putBoolean("serverShield", serverShield)
            .putString("serverAnnounce", serverAnnounce)
            .putString("heroToken", heroToken)
            .putString("heroName", heroName)
            .putString("heroLastCheck", heroLastCheck)
            .putString("keywords", acceptKeywords.joinToString("|"))
            .apply()
    }

    fun statusJson(): String = buildString {
        append("{\"enabled\":").append(enabled)
        append(",\"dryRun\":").append(dryRun)
        append(",\"minFare\":").append(minFare)
        append(",\"maxFare\":").append(maxFare)
        append(",\"cooldownMs\":").append(cooldownMs)
        append(",\"maxPerMinute\":").append(maxPerMinute)
        append(",\"zones\":\"").append(zones.joinToString("|")).append("\"")
        append(",\"minPerKm\":").append(minPerKm)
        append(",\"maxDistanceKm\":").append(maxDistanceKm)
        append(",\"record\":").append(record)
        append(",\"genericCta\":").append(genericCta)
        append(",\"confirmCta\":").append(confirmCta)
        append(",\"minKm\":").append(minKm)
        append(",\"botVersion\":\"").append(botVersion).append("\"")
        append(",\"deviceId\":\"").append(backendDeviceId).append("\"")
        append(",\"expiresAt\":\"").append(backendExpiresAt).append("\"")
        append(",\"role\":\"").append(backendRole).append("\"")
        append(",\"features\":\"").append(backendFeatures).append("\"")
        append(",\"serverBidDelay\":").append(serverBidDelay)
        append(",\"serverBidDelayLocked\":").append(serverBidDelayLocked)
        append(",\"ctaDelayMs\":").append(ctaDelayMs)
        append(",\"backendUrl\":\"").append(backendUrl).append("\"")
        append(",\"backendUser\":\"").append(backendUser).append("\"")
        append(",\"backendLoggedIn\":").append(backendToken.isNotEmpty())
        append(",\"backendMsg\":\"").append(backendMsg.replace("\"","'")).append("\"")
        append(",\"heroTokenSet\":").append(heroToken.isNotEmpty())
        append(",\"heroName\":\"").append(heroName.replace("\"","'")).append("\"")
        append(",\"heroLastCheck\":\"").append(heroLastCheck.replace("\"","'")).append("\"")
        append(",\"serviceConnected\":").append(AutoAcceptService.instance != null)
        append(",\"strikes\":").append(LogStore.clickCount)
        append(",\"seen\":").append(LogStore.seenCount)
        append("}")
    }
}
