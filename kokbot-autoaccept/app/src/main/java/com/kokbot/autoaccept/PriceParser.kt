package com.kokbot.autoaccept

/**
 * แยก "ราคา" ออกจากข้อความบนการ์ดออเดอร์
 * รองรับ: "₭ 25,000" / "25,000 K" / "25.000 LAK" / "25 000" / "25K" / "1,250,000₭"
 */
object PriceParser {

    /** ระดับหลักฐานของราคาที่เลือก (เลขมาก = มั่นใจมาก) — โชว์ใน log เป็น t0/t2/t3 */
    const val TIER_LOOSE = 0        // เลขล้วน / K-suffix (25K) — เอาค่ามากสุด (กฎเดิม)
    const val TIER_FORMATTED = 2    // 25,000 / 25.000 / 25 000
    const val TIER_CURRENCY = 3     // ₭ 25,000 / 25,000 ກີບ / LAK 25,000

    data class Fare(val price: Long, val tier: Int)

    private const val MIN_PRICE = 100L
    private const val MAX_PRICE = 100_000_000L

    private val pureNumber = Regex("""\d{1,3}(?:[.,\s]\d{3})+|\d{2,9}""")
    private val kSuffixRe = Regex("""(?i)(\d{1,3})\s*k\b""")
    private val orderIdRe = Regex("""(?:#|No\.?|ORDER|ອໍເດີ)\s*([A-Za-z0-9\-]{4,20})""", RegexOption.IGNORE_CASE)
    private val curBefore = Regex("""(?i)(?:₭|฿|ກີບ|\b(?:LAK|KIP|THB|BAHT))\s*$""")
    private val curAfter = Regex("""(?i)^\s*(?:₭|฿|ກີບ|\b(?:LAK|KIP|THB|BAHT))""")
    private val unitAfter = Regex("""(?i)^\s*(?:km|k\.m\.?|ກິໂລແມັດ|ກມ\.?|ແມັດ|ມມ|ມ\.|m(?:eter)?s?|min(?:ute)?s?|ນາທີ|ຊົ່ວໂມງ|ຊມ\.?|h(?:ou)?rs?|%)(?=\s|$|[|·•,;)\]/-])""")
    private val idBefore = Regex("""(?i)(?:#|\bNo\.?|\bID\b|\bORDER\b|ອໍເດີ)\s*$""")

    fun pick(texts: List<String>): Fare? {
        var bestCur = 0L
        var bestFmt = 0L
        var bestLoose = 0L
        for (raw in texts) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            val kBase = kSuffixRe.find(s)?.groupValues?.get(1)?.toLongOrNull()
            if (kBase != null && kBase in 5..999 && kBase * 1000 > bestLoose) bestLoose = kBase * 1000
            for (m in pureNumber.findAll(s)) {
                val a = m.range.first
                val b = m.range.last + 1
                if (a > 0 && s[a - 1].isDigit()) continue
                if (b < s.length && s[b].isDigit()) continue
                val v = toLong(m.value) ?: continue
                if (v !in MIN_PRICE..MAX_PRICE) continue
                val before = s.substring(0, a)
                val after = s.substring(b)
                if (curBefore.containsMatchIn(before) || curAfter.containsMatchIn(after)) {
                    if (v > bestCur) bestCur = v
                    continue
                }
                if (unitAfter.containsMatchIn(after)) continue
                if (idBefore.containsMatchIn(before)) continue
                if (m.value.indexOfAny(charArrayOf(',', '.', ' ')) >= 0) {
                    if (v > bestFmt) bestFmt = v
                } else if (v > bestLoose) bestLoose = v
            }
        }
        return when {
            bestCur > 0L -> Fare(bestCur, TIER_CURRENCY)
            bestFmt > 0L -> Fare(bestFmt, TIER_FORMATTED)
            bestLoose > 0L -> Fare(bestLoose, TIER_LOOSE)
            else -> null
        }
    }

    fun fare(texts: List<String>): Long? = pick(texts)?.price

    /** API เดิม — ให้ผลตามกฎใหม่ (ใช้ต่อในเส้นทาง legacy โดยไม่ต้องแก้ call site) */
    fun parse(text: String?): Long? = if (text.isNullOrBlank()) null else fare(listOf(text))

    /** มี "ราคาชัดจัด" (ติดสกุลเงิน หรือเลขหลักพัน) — ใช้ตัดสินว่ากล่องรอบปุ่มคือการ์ดแล้ว */
    fun hasStrongPrice(text: String): Boolean {
        val f = pick(listOf(text)) ?: return false
        return f.tier >= TIER_FORMATTED
    }

    /** เรียกตอน service เริ่ม — บังคับคอมไพล์ regex ล่วงหน้า กันหน่วงรอบแรก */
    fun warmUp() {
        pick(listOf("₭ 25,000", "3.2 km", "#A1B2C3"))
        distanceKm("3.2 km"); distanceKm("Distance 15.5 km · Pick-up 0.7 km")
        pickupKm("Pick-up 0.7 km · Distance 15.5 km")
        orderId("ອໍເດີ #A1B2C3")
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

    /** ดึงเลขออเดอร์ (ถ้ามี) เพื่อใช้เป็น signature กันกดซ้ำ
     *  ต้องมีตัวเลขอย่างน้อย 1 ตัว — field 6 ธ.ค. เจอ regex จับชื่อสถานที่ ("keokoummane")
     *  จากบรรทัดที่อยู่มาเป็ oid ทำให้ออเดอร์คนละใบที่ไปที่เดียวกันชน sig เดียวกันโดน GATE seen กลืน */
    fun orderId(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val m = orderIdRe.find(text) ?: return null
        val id = m.groupValues[1]
        return if (id.any { it.isDigit() }) id else null
    }

    private val kmRe = Regex("""([0-9]+(?:[.,][0-9]+)?)\s*(?i:km|k\.m\.?)""")
    /** ระยะทริป — "Distance 15.5 km" (อังกฤษ) / "ໄລຍະທາງ|1.3 km" (ลาว: ชื่อกับค่าคนละโหนด TextBag รวมด้วย |) */
    private val tripLabelRe = Regex("""(?i)Distance\D{0,4}([0-9]+(?:[.,][0-9]+)?)""")
    /** ระยะไปรับ — "Pick-up 0.7 km" (อังกฤษ) / "ຮັບຜູ້ໂດຍສານ|0.7 km" (ลาว) — เจ้าของตั้งใจให้ "ระยะรับงาน" เช็คค่านี้
     *  gap \D{0,4} พอดีข้ามตัวคั่น | เท่านั้น กันหลุดไปกินเลขของแถวถัดไป */
    private val pickupLabelRe = Regex("""(?i)Pick-?up\D{0,4}([0-9]+(?:[.,][0-9]+)?)""")

    /** ระยะทาง (กม.) จากข้อความการ์ด เช่น "3.2 km" — ยึดระยะทริป ("Distance X km") เป็นหลัก
     *  ไม่มี label → ใช้ค่ามากสุดจากทุกค่าที่เจอ (พฤติกรรมเดิม กัน null บนจอลาว) */
    fun distanceKm(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val labeled = tripLabelRe.find(text)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        if (labeled != null) return labeled
        var best: Double? = null
        for (m in kmRe.findAll(text)) {
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            if (best == null || v > best!!) best = v
        }
        return best
    }

    /** มี label ระยะชัด (Pick-up/Distance/ຮັບຜູ້ໂດຍສານ/ໄລຍະທາງ) — ใช้เลือกโหนดระยะที่จำใน CardMemory ให้ตรงตัว */
    fun hasDistanceLabel(text: String): Boolean =
        text.contains("Distance", true) || text.contains("Pick-up", true) || text.contains("Pickup", true)

    /** ระยะไปรับสินค้า (กม.) — "Pick-up/ຮັບຜູ້ໂດຍສານ X km" เป็นหลัก
     *  เจอแต่ label ທາງທຣິບ (ໄລຍະທາງ/Distance) โดยไม่มี label ຈຸດຮັບ → null (ค่าที่เห็นคือระยะทริป ห้ามเดาเป็นระยะไปรับ — เคยทำให้รับออเดอร์ไปรับไกลผิดๆ)
     *  ไม่มี label เลย → ค่าน้อยสุดของทุก km ที่เจอ (ค่าน้อยมักเป็นจุดรับ); ไม่มีเลย → null */
    fun pickupKm(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val labeled = pickupLabelRe.find(text)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        if (labeled != null) return labeled
        if (tripLabelRe.containsMatchIn(text)) return null
        var best: Double? = null
        for (m in kmRe.findAll(text)) {
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            if (best == null || v < best!!) best = v
        }
        return best
    }
}
