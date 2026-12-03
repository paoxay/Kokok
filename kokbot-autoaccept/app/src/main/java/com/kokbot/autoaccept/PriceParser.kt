package com.kokbot.autoaccept

/**
 * แยก "ราคา" ออกจากข้อความบนการ์ดออเดอร์
 * รองรับ: "₭ 25,000" / "25,000 K" / "25.000 LAK" / "25 000" / "25K" / "1,250,000₭"
 */
object PriceParser {

    private val currencyWords = Regex("""(?i)(₭|LAK|KIP|ກີບ|kip|lak|k\b|฿|baht|thb)""")
    private val pureNumber = Regex("""\d{1,3}(?:[.,\s]\d{3})+|\d{2,9}""")

    /** คืนค่าราคาที่ "น่าจะเป็น" มากที่สุดในข้อความ หรือ null ถ้าไม่พบ */
    fun parse(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        var s = text.trim()
        // เก็บตัวคูณ K (25K => 25,000) ก่อนลบตัวอักษร
        val kSuffix = Regex("""(?i)(\d{1,3})\s*k\b""").find(s)
        s = s.replace(currencyWords, " ")
        val cands = mutableListOf<Long>()
        for (m in pureNumber.findAll(s)) {
            val raw = m.value
            val v = toLong(raw) ?: continue
            if (v in 100L..100_000_000L) cands.add(v)
        }
        if (kSuffix != null) {
            val base = kSuffix.groupValues[1].toLongOrNull()
            if (base != null && base in 5..999) cands.add(base * 1000)
        }
        // ราคาออเดอร์มักเป็นตัวเลขที่มากที่สุดบนการ์ด (ระยะทาง/เวลามักน้อยกว่า)
        return cands.maxOrNull()
    }

    private fun toLong(raw: String): Long? {
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        // "25.000" หรือ "25,000" หรือ "25 000" => 25000 ; แต่ "25" => 25
        val seps = raw.count { it == ',' || it == '.' || it == ' ' }
        return when {
            seps > 0 && digits.length >= 4 -> digits.toLongOrNull()
            seps == 0 -> digits.toLongOrNull()
            else -> digits.toLongOrNull()
        }
    }

    /** ดึงเลขออเดอร์ (ถ้ามี) เพื่อใช้เป็น signature กันกดซ้ำ */
    fun orderId(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val m = Regex("""(?:#|No\.?|ORDER|ອໍເດີ)\s*([A-Za-z0-9\-]{4,20})""", RegexOption.IGNORE_CASE).find(text)
        return m?.groupValues?.get(1)
    }

    private val kmRe = Regex("""([0-9]+(?:[.,][0-9]+)?)\s*(?:km|KM|ກິໂລແມັດ)""")

    /** ระยะทาง (กม.) จากข้อความการ์ด เช่น "3.2 km" */
    fun distanceKm(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        var best: Double? = null
        for (m in kmRe.findAll(text)) {
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            if (best == null || v > best!!) best = v
        }
        return best
    }
}
