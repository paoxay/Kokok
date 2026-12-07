package com.kokbot.autoaccept

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import java.io.File
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Collections
import kotlin.math.max
import kotlin.math.min

class AutoAcceptService : AccessibilityService() {

    companion object {
        @Volatile var instance: AutoAcceptService? = null
            private set
        private const val MAX_ANCESTOR_DEPTH = 7
        private const val MAX_CLICK_PER_SCAN = 1
        /** ตรวจสิทธิ์กับ backend ทุก 15 วินาที — หมดอายุ/ถูกปิด = เด้งออกทันที (เหมือนบอทเดิม) */
        private const val AUTH_CHECK_MS = 15 * 1000L
        /** นักล่า CTA ເອີ້ນລົດ — โพลหาปุ่มทุก 15ms หลังกดรับ (ค้นแบบ native เร็วกว่าเดินต้นไม้) */
        private const val CTA_HUNT_MS = 15L
        /** หน่วงก่อนแตะพิกัด CTA แบบ speculative — popup มองเห็นก่อน a11y รายงาน ~60-90ms */
        private const val CTA_SPEC_MS = 120L    // ค่าเริ่มต้นด่าน 1 — ตัวจริงปรับตัวเอง (ctaSpecDelayMs เรียนจังหวะ popup ของเครื่องนั้นๆ)
        private const val CTA_GRACE_MS = 50L    // ด่าน 2: หลังด่าน 1 ยิงไป 50ms ยังเห็นปุ่มอยู่ = ยิงไม่เข้า → ตัวสำรองกดตาม (เช็คปุ่มจริงก่อนกดเสมอ)
        private const val POLL_MS = 15L      // ค้อนค้นหา: ความถี่สำรอจนพบปุ่มຍອມຮັບ (ไม่รอ event ระบบ)
        /** Flash Strike: จังหวะค้อนแตะ (ms) */
        private const val FLASH_MS = 40L
        /** notification สถานะสด (LOW เงียบ) — เจ้าของเช็กว่าบอทยังมีชีวิตขณะอยู่ในแอป target โดยไม่ต้องสลับหน้า */
        private const val NOTIF_ID = 1001
        private const val NOTIF_CHANNEL = "status"
        /** อัปเดต notification ช้าสุด ~3 วิ — เพิ่มในครั้งค้อนค้นหา (pollHammer) ไม่เพิ่ม runnable ใหม่ */
        private const val NOTIF_MS = 3_000L
        /** คำหลักหลักใช้โปรบ/กดแบบเร็ว — ຍອມຮັບ คือปุ่มจริงบนแอป (owner ยืนยัน 2026-12-04) */
        private const val PROBE_PRIMARY = "Accept"
        private val PROBE_KEYWORDS = listOf("Accept")
        /** การ์ดจริงบนจอ OPPO อยู่ ~5-6 ชั้นเหนือปุ่ม — tight = ชั้นแรกสุดที่เจอราคาชัด จึงหยุดที่การ์ดพอดี ไม่กลืนการ์ดข้างๆ */
        private const val CARD_CLIMB_MAX = 7
        private const val MAX_CARD_TEXT = 400
        private const val WATCH_WINDOW_MS = 200L
        private const val WATCH_STEP_MS = 15L
        private const val SKIP_LOG_MS = 1_500L
        private const val R_MISS = 0
        private const val R_SEEN = 1
        private const val R_CLICKED = 2
        private val priceCurRe = Regex("""(?i)(₭|LAK|KIP|ກີບ|kip|lak|k\b|฿|baht|thb)""")
        private val digitRe = Regex("\\d")
        private val pureNumRe = Regex("""^\d{1,3}([.,]\d{3})+$""")

        /** NetBubble: เปิด/ปิดปุ่มลอยเช็คเน็ตจาก UI (MainActivity) — แยกจาก logic การแข่งของ service */
        fun setNetBubble(on: Boolean) {
            Cfg.netBubble = on
            val s = instance
            s?.let { Cfg.save(it) }
            if (on) s?.let { NetBubble.show(it) } else NetBubble.hide()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val recThread = android.os.HandlerThread("kokbot-rec").apply { start() }
    private val recHandler = Handler(recThread.looper)
    private val seen = Collections.synchronizedMap(HashMap<String, Long>())
    private val clickTimes = Collections.synchronizedList(ArrayList<Long>())
    private var pendingConfirmUntil = 0L
    private var burstStartAt = 0L
    private var watchQueued = false
    private var confirmScanQueued = false
    private var lastSkipLogAt = 0L
    private var lastUiHash = 0
    /** ปุ่ม CTA ยืนยัน — ລາວ: ເອີ້ນລົດ / ອັງກິດ: Request */
    private val CTA_LABELS = listOf("Request")
    private var lastBackAt = 0L
    private var confirmAt = 0L
    @Volatile private var confirmDone = true
    private var recCount = 0
    private var lastLoginWarnAt = 0L
    private var scanPending = false
    @Volatile private var lastClickAt = 0L
    @Volatile private var lastXTryAt = 0L
    @Volatile private var lastClickSig = ""
    /** บัญชีดำ "การ์ดผี" — sig ของออเดอร์ที่เพิ่งกด X ปิด popup (ลูกค้าแช่) เก็บค่า = เวลาหมดอายุ (ms)
     *  กันบอทไปขอการ์ดตายซ้ำจน popup เปิด-ปิดวนลูปแล้วบังออเดอร์ใหม่ (field 22:21-22:24 พบวนทุก 45-60 วิ) */
    private val declined = HashMap<String, Long>()
    private val DECLINED_TTL_MS = 90_000L
    /** จำนวนปุ่ม Accept ที่เห็นล่าสุดจาก walk จริง (>1 = หลายการ์ดซ้อน → mem path เสี่ยงอ่านการ์ดข้างเคียง ต้องวัดใหม่) */
    @Volatile private var lastBtnCount = 1
    private var lastTurboAt = 0L
    private var lastRateLogAt = 0L
    private var lastFailLogAt = 0L
    /** throttle notification สถานะ + จุดอ้างอิงตอนต่อ service (ฐานนับ "ວິ ໜ້າ" ก่อนจะมี scan ครั้งแรก — กันเลข epoch) */
    private var lastNotifAt = 0L
    private var notifBaseAt = 0L
    /** คำสัญญาณว่าลูกค้ายกเลิกออเดอร์ (ຍົກເລີກ) — ใช้รีเซ็ตสถานะให้กดออเดอร์ใหม่ได้ทันที */
    private val cancelWords = listOf("cancelled", "canceled", "cancel")
    private val cancelProbes = cancelWords.map { it.take(3) }.distinct()
    private var cancelActive = false
    private var lastScanDoneAt = 0L
    private var lastRecAt = 0L
    private var lastPurgeAt = 0L
    private var lastCancelCheckAt = 0L
    private var lastFullScanAt = 0L
    private var probeWasTrue = false
    private var firstSightAt = 0L
    /** ຈຳตำแหน่งໂຫນດລາຄາ/ລະຍະຫ່າງຂອງກາດອໍເດີລ່າສຸດ — ອໍເດີຖັດໄປອ່ານກົງຈຸດ (~8 IPC แทน 20-50) */
    private class CardMemory(
        val tightLevel: Int, val pricePath: List<Int>, val distPath: List<Int>?,
        val btnW: Int, val btnH: Int, val at: Long,
        /** index path จาก root ถึงปุ่มรับ — native search มองไม่เห็นปุ่มบนต้นไม้ลึก → ใช้ path นี้แทน */
        var btnPath: List<Int>? = null
    )
    private var cardMem: CardMemory? = null

    private fun runScanNow() {
        try {
            scan(rootInActiveWindow)
        } catch (t: Throwable) {
            LogStore.add("scan error: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    private val scanTask = Runnable { runScanNow() }
    private val scanRunner = Runnable {
        scanPending = false
        lastScanDoneAt = System.currentTimeMillis()
        runScanNow()
    }

    /** ขอสแกน: จอเงียบ >200ms → ทันที; ช่วง event ถล่ม → ห่างจาก "เวลาเริ่มสแกนก่อนหน้า" อย่างน้อย scanMs (ไม่ทิ้ง event) */
    private fun requestScan(now: Long) {
        if (scanPending) return
        val delay: Long
        if (now - lastScanDoneAt > 200L) { burstStartAt = now; delay = 0L }
        else delay = (lastScanDoneAt + Cfg.scanMs.coerceIn(30L, 500L) - now).coerceAtLeast(0L)
        scanPending = true
        handler.postDelayed(scanRunner, delay)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != Cfg.TARGET_PKG) return
        if (!Cfg.enabled) return
        val now = System.currentTimeMillis()
        // Turbo: พยายามกดทันทีแบบอินไลน์ ไม่รอตัวจัดตารางเวลา (เช็คราคาแวบเดียวตาม minFare/minKm ที่ตั้ง)
        if (Cfg.turbo && !flashActive() && now >= pendingConfirmUntil && now - lastTurboAt >= 15L) {
            lastTurboAt = now
            turboClick(now)
        }
        requestScan(now)
        maybeRecord()
        if (now < pendingConfirmUntil && !confirmScanQueued) {
            confirmScanQueued = true
            handler.postDelayed({ confirmScanQueued = false; scanTask.run() }, 80)
        }
    }

    /** ตรวจ token กับเซิร์ฟเวอร์เป็นระยะ — ไม่ valid ล้าง token แล้วบอทล็อกตัวเอง */
    private val authTick: Runnable = object : Runnable {
        override fun run() {
            if (Cfg.backendToken.isNotEmpty()) {
                Backend.revalidate(this@AutoAcceptService) { valid ->
                    if (!valid) {
                        LogStore.add("LOCKED: session ไม่ผ่าน — กรุณาล็อกอินใหม่ในหน้าแอป")
                        handler.post {
                            try {
                                android.widget.Toast.makeText(
                                    this@AutoAcceptService,
                                    "บัญชีหมดอายุหรือถูกปิด — กรุณาล็อกอินใหม่",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            }
            handler.postDelayed(this, AUTH_CHECK_MS)
        }
    }

    /**
     * นักล่า CTA ເອີ້ນລົດ ความเร็วสูงสุด — เริ่มทันทีหลังกดຮັບວຽກ
     * ใช้ findAccessibilityNodeInfosByText (ค้นฝั่ง native) หาปุ่มแล้วกดเลย ไม่รอรอบสแกนปกติ
     * หยุดเมื่อสำเร็จ หรือหมดหน้าต่าง pendingConfirmUntil
     */
    /** ຈຳພິກັດປຸ່ມ CTA (ເອີ້ນລົດ/Request) ຈາກຮອບທີ່ສຳເລັດ — ໃຊ້ແຕະພະນານາມາຕອນ ~110ms ທີ່ popup ໂປງເປັນຮູບແລ້ວແຕ່ລະບົບຍັງບໍ່ລາຍງານ (ໄວກວ່າລໍ event) */
    @Volatile private var ctaRect: Rect? = null
    @Volatile private var ctaRectAt = 0L
    @Volatile private var ctaSpecTappedAt = 0L
    /** latch: ກົດ/ແຕະ ເອີ້ນລົດ ຄັ້ງດຽວຕໍ່ອໍເດີ — ປົດຕໍ່ອໍເດີໃໝ່ (ກົດຮັບໃໝ່) / CANCEL / RETRY */
    @Volatile private var ctaFiredAt = 0L
    /** จังหวะยิงด่าน 1 แบบเรียนรู้ — แต่ละเครื่อง popup พร้อมไม่พร้อมกัน (OPPO ~150-180ms, เครื่องช้ากว่านานกว่า)
     *  ด่าน 2 กดสำเร็จเมื่อไหร่ = จับจังหวะนั้นลบ 25ms ไปตั้งรอบหน้า / ด่าน 1 สำเร็จ = ลดลง 15ms ไปเร็วขึ้นเรื่อยๆ จนเริ่มพลาดแล้วด่าน 2 ดึงกลับ */
    @Volatile private var ctaSpecDelayMs = CTA_SPEC_MS
    /** แตะจุดกลาง rect ด้วย gesture 12ms — ใช้ร่วมกันทั้ง ctaSpecTap/flashHammer/declineByX */
    private fun tapAt(r: Rect): Boolean {
        return try {
            val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 12))
                .build()
            dispatchGesture(g, null, null)
        } catch (_: Throwable) { false }
    }

    private val ctaSpecTap = Runnable {
        LogStore.add("SPEC fired (confirmDone=$confirmDone rect=${ctaRect != null})")
        if (confirmDone) return@Runnable
        val r = ctaRect ?: run { LogStore.add("SPEC skip: no rect"); return@Runnable }
        if (System.currentTimeMillis() - ctaRectAt > 30 * 60_000L) { ctaRect = null; return@Runnable }
        try {
            if (tapAt(r)) {
                ctaSpecTappedAt = System.currentTimeMillis()
                ctaFiredAt = ctaSpecTappedAt   // ຄັ້ງດຽວຕໍ່ອໍເດີ — ບໍ່ກົດ ເອີ້ນລົດ ຊ້ຳອີກ
                LogStore.add("CTA SPEC TAP +${ctaSpecTappedAt - lastClickAt}ms (ພະນານາມາ)")
            } else {
                LogStore.add("SPEC dispatch=false (ລະບົບປະຕິເສດ gesture ຕອນນັ້ນ)")
            }
        } catch (t: Throwable) {
            LogStore.add("SPEC error: ${t.javaClass.simpleName}")
        }
    }

    /** ค้อนค้นหา — ไม่รอ event จากระบบ: เรียก turboClick เองทุก 25ms (ค้นหา+อ่านการ์ด+กรองเท่านั้น ไม่แตะเองมั่ว)
     *  กัน event หลุด/มาช้า (ตอนจอเพิ่งสว่าง/แอปอัปเดตชุดใหญ่) → เจอปุ่มเร็วเท่าที่ต้นไม้เปิดให้เห็น
     *  งดช่วงรอ popup ເອີ້ນລົດ (กันไปกดການດຫຼัง popup) และเว้น 15ms ร่วมกับเส้นทาง event กันทำงานซ้ำ */
    private val pollHammer: Runnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (now - lastNotifAt > NOTIF_MS) postStatusNotif(now)   // อัปเดต notification สถานะ ≥3 วิ/ครั้ง — ทุก branch (รวมโหมดหยุด/LOCKED)
            if (!Cfg.enabled || !Cfg.turbo || Cfg.backendToken.isEmpty()) {
                handler.postDelayed(this, 500L); return
            }
            if (now < pendingConfirmUntil) {
                // ช่วงรอ popup: ตื่นถี่ขึ้น (30ms) — พอหน้าต่างหมดเข้าโหมดล่าทันที ไม่ต้องรอรอบ sleep เดิม (เคย 100ms = เสียเปรียบตอนแย่งติดๆ)
                handler.postDelayed(this, 30L); return
            }
            if (now - lastTurboAt >= 15L) {
                try {
                    val root = rootInActiveWindow
                    if (root != null && root.packageName == Cfg.TARGET_PKG) {
                        lastTurboAt = now
                        closeStuckPopup(root, now)
                        turboClick(now)
                    }
                } catch (_: Throwable) {
                }
            }
            handler.postDelayed(this, POLL_MS)
        }
    }

    // ── notification สถานะสด: โชว์ว่าบอทยังมีชีวิต ขณะอยู่ในแอป target ──

    /** สร้าง channel สถานะ — LOW: ไม่มีเสียง ไม่สั่น */
    private fun createStatusChannel() {
        val ch = NotificationChannel(NOTIF_CHANNEL, "ສະຖານະບອດ", NotificationManager.IMPORTANCE_LOW)
        ch.setSound(null, null)
        ch.enableVibration(false)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }

    /** โพสต์/อัปเดต notification สถานะ — ไม่มีสิทธิ์ POST_NOTIFICATIONS หรือถูกปิดแจ้งเตือน = ข้ามเงียบๆ (บอทห้ามตายเพราะ notification) */
    private fun postStatusNotif(now: Long) {
        lastNotifAt = now
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (!nm.areNotificationsEnabled()) return
            val title = when {
                Cfg.backendToken.isEmpty() -> "○ LOCKED"
                Cfg.enabled -> "● ຜີນ້ອຍ LIVE"
                else -> "○ ຜີນ້ອຍ ຢຸດ"
            }
            // "ວິ ໜ້າ" = หลัง scan ครั้งล่าสุด (turbo หรือ scanRunner — เอาอันที่ใหม่กว่า; ก่อนมี activity จุดนับจากตอนต่อ service กันเลข epoch)
            val lastAct = maxOf(lastTurboAt, lastScanDoneAt, notifBaseAt)
            val text = "ສະແກນ ${((now - lastAct).coerceAtLeast(0L)) / 1000L} ວິ ໜ້າ · ເຫັນ ${LogStore.seenCount} · ກົດ ${LogStore.clickCount} · ₭≥${fmt(Cfg.minFare)} · ≤${Cfg.maxDistanceKm}ກມ · build .18"
            val n = Notification.Builder(this, NOTIF_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            nm.notify(NOTIF_ID, n)
        } catch (_: Throwable) {
        }
    }

    /** เวลา BACK ล่าสุดที่ใช้ปิด popup ปฏิเสธ — กันกดถี่เกิน (อาจหลุดออกจากแอป) */
    private var lastBackDeclineAt = 0L

    /** ปิด popup ปฏิเสธ — 4 ชั้น: จำพิกัด → ค้นชื่อ(ทุกรูปแบบ ×✕✖xX/Close/ປິດ) → แตะมุมขวาบน sheet → BACK
     *  (ปุ่ม X จริงบนแอปเป็นตัว × บางๆ ไร้กรอบ อยู่มุมขวาบนของ sheet — บางรอบอาจไม่มี label ให้ค้น) */
    private fun declineByX(ctaNode: AccessibilityNodeInfo): Boolean {
        // 1) ພິກັດ X ທີ່ເຄີຍຈຳໄວ້ (ອາຍຸຕາມ lease ຂອງ X ເອງ)
        val xr = flashXRect
        if (xr != null && System.currentTimeMillis() - flashXRectAt < 30 * 60_000L) {
            if (tapAt(xr)) return true
        }
        // 2) ຄົ້ນຊື່ປຸ່ມປິດທຸກຮູບแบบ — × ✕ ✖ x X Close ປິດ (ไม่ต้อง clickable ก็แตะกลางข้อความได้)
        var pop = ctaNode.parent
        var d = 0
        var sheet: AccessibilityNodeInfo? = null
        while (pop != null && d < 6) {
            var found = false
            walk(pop, 0) { n2 ->
                if (found) return@walk
                val l2 = (n2.text ?: n2.contentDescription)?.toString()?.trim() ?: return@walk
                val isX = l2.length <= 12 && (
                    l2 == "×" || l2 == "✕" || l2 == "✖" ||
                    l2.equals("x", false) || l2.equals("X", false) ||
                    l2.equals("Close", true) || l2.equals("ປິດ", true) || l2.contains("close", true))
                if (isX) {
                    val r2 = Rect(); n2.getBoundsInScreen(r2)
                    if (r2.width() > 0 && r2.height() > 0 && r2.width() < 300) {
                        flashXRect = r2
                        flashXRectAt = System.currentTimeMillis()
                        found = if (n2.isClickable || hasClickableAncestor(n2)) tapFast(n2) || tapAt(r2) else tapAt(r2)
                    }
                }
            }
            if (found) return true
            if (sheet == null) {
                val rr = Rect(); pop.getBoundsInScreen(rr)
                if (rr.width() > 300) sheet = pop
            }
            pop = pop.parent; d++
        }
        // 3) หา X แบบเรขาคณิต: sheet = ancestor ใหญ่สุดที่อยู่ครึ่งล่างของจอ; X = โหนดเล็กในโซน 15% บน + 40% ขวาของ sheet
        val scrH = resources.displayMetrics.heightPixels
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        var p = ctaNode.parent
        var dd = 0
        while (p != null && dd < 10) {
            val r = Rect(); p.getBoundsInScreen(r)
            if (r.top >= scrH * 35 / 100 && r.width() >= 500 && r.height() >= 350) {
                val area = r.width().toLong() * r.height().toLong()
                if (area > bestArea) { bestArea = area; best = p }
            }
            p = p.parent; dd++
        }
        val sh = best
        if (sh != null) {
            val sr = Rect(); sh.getBoundsInScreen(sr)
            var xnode: AccessibilityNodeInfo? = null
            var xArea = Int.MAX_VALUE
            walk(sh, 0) { n2 ->
                if (xnode != null) return@walk
                val r2 = Rect(); n2.getBoundsInScreen(r2)
                if (r2.width() in 10..170 && r2.height() in 10..170 &&
                    r2.top <= sr.top + sr.height() * 15 / 100 &&
                    r2.centerX() >= sr.left + sr.width() * 60 / 100) {
                    val a2 = r2.width() * r2.height()
                    if (a2 < xArea) { xArea = a2; xnode = n2 }
                }
            }
            val xn = xnode
            if (xn != null) {
                val r3 = Rect(); xn.getBoundsInScreen(r3)
                flashXRect = r3
                flashXRectAt = System.currentTimeMillis()
                LogStore.add("DECLINE: เจอ X เรขาคณิต ${r3.left},${r3.top} (${r3.width()}x${r3.height()})")
                return tapAt(r3)
            }
            // ไม่เจอโหนด X → แตะจุดกลางมุมขวาบนของ sheet ใหญ่จริง (ตามพิกัดจริงจากหน้าจอ owner)
            val gx = (sr.right - sr.width() * 0.14f).toInt()
            val gy = (sr.top + sr.height() * 0.07f).toInt()
            LogStore.add("DECLINE: แตะมุมขวาบน sheet ${sr.width()}x${sr.height()} @${gx},${gy}")
            return tapAt(Rect(gx - 40, gy - 40, gx + 40, gy + 40))
        }
        // 4) ทางสุดท้าย: BACK ปิด sheet (เว้น 2.5 วิ กันกดถี่จนหลุดออกจากแอป)
        val nowB = System.currentTimeMillis()
        if (nowB - lastBackDeclineAt > 2_500L) {
            lastBackDeclineAt = nowB
            LogStore.add("DECLINE: ใช้ BACK ปิด popup")
            return try { performGlobalAction(GLOBAL_ACTION_BACK) } catch (_: Throwable) { false }
        }
        return false
    }

    /** parse "l,t,r,b" → Rect (null ถ้ารูปแบบผิด) */
    private fun parseRect(s: String?): Rect? {
        if (s.isNullOrBlank()) return null
        val p = s.split(',').mapNotNull { it.trim().toIntOrNull() }
        if (p.size != 4) return null
        return Rect(p[0], p[1], p[2], p[3])
    }

    private fun rectStr(r: Rect?): String = if (r == null) "" else "${r.left},${r.top},${r.right},${r.bottom}"

    // ── Flash Strike: จำพิกัดปุ่ม (ค้อนแตะ) + X ปิด popup — เขียนลง Cfg ข้ามรีสตาร์ท ──
    private var flashRect: Rect? = null
    private var flashRectAt = 0L
    private var flashXRect: Rect? = null
    private var flashXRectAt = 0L
    private var lastDeclineAt = 0L
    private var lastDeclineLogAt = 0L
    private var lastFlashLogAt = 0L
    private var flashNoRectWarned = false
    /** ເວລາກົດເອີ້ນລົດສຳເລັດລ່າສຸດ — ພັກຄ້ອນແຕະ 2.5 ວິ ກັບຍິງຊ້ຳ (ເອີ້ນລົດຄັ້ງດຽວພອຍຕໍ່ອໍເດີ) */
    private var lastStrikeAt = 0L

    /** Flash ใช้งานจริง = เปิดสวิตช์ + มีพิกัดที่ยังไม่หมดอายุ — ถ้ายังไม่มีพิกัด ให้โหมดปกติทำงานแทน (สลับเป็น Flash เองเมื่อจำพิกัดได้) */
    private fun flashActive(): Boolean =
        Cfg.flash && flashRect != null && System.currentTimeMillis() - flashRectAt < 30 * 60_000L

    /** ຄ້ອນແຕະ Flash — ແຕະພິກັດປຸ່ມຍອມຮັບທຸກ 50ms ບໍ່ອ່ານຫຍັງເລີຍ (ໄວເທົ່າອໍໂຕຄລິກ) — ໃຊ້ພວກຢູ່ໜ້າລໍອໍເດີຂອງ KOKOK ເທົ່ານັ້ນ */
    private val flashHammer = object : Runnable {
        override fun run() {
            if (!Cfg.flash || !Cfg.enabled || Cfg.backendToken.isEmpty()) { handler.postDelayed(this, 200L); return }
            val now = System.currentTimeMillis()
            val a = flashRect
            if (a == null || now - flashRectAt > 30 * 60_000L) {
                if (!flashNoRectWarned) { flashNoRectWarned = true; LogStore.add("FLASH: ຍັງບໍ່ມີພິກັດ — ໃຊ້ໂໝດປົກກະຕິແທນ (ຈະສະຫຼັບເປັນ Flash ເອງ ເມື່ອກົດສຳເລັດ 1 ອໍເດີ)") }
                handler.postDelayed(this, 500L); return
            }
            // ຫ້າມຍ້ຳເອີ້ນລົດຊ້ຳ: ພັກ 2.5 ວິ ຫຼັງກົດສຳເລັດ (a11y ລາຍງານຊ້າ 1 ເຟຣມ → ບໍ່ຍິງຊ້ຳ/ປະຕິເສດອໍເດີທີ່ກົດໄປແລ້ວ)
            if (now - lastStrikeAt < 2_500L) { handler.postDelayed(this, FLASH_MS); return }
            // ປ້ອງກັນ: ແຕະພຽງໜ້າຈໍ KOKOK ເທົ່ານັ້ນ + ບໍ່ແຕະຕອນ popup ກຳລັງຕັດສິນລາຄາ
            if (now >= pendingConfirmUntil) {
                val pkg = rootInActiveWindow?.packageName?.toString()
                if (pkg == Cfg.TARGET_PKG) {
                    // ເບິ່ງກ່ອນ: ຖ້າ popup CTA ໂປ໇ແລ້ວ = ຄ້ອນແຕະຕົກຜົນ ໃຫ້ນັກລ່າຕັດສິນ (ໄວກວ່າ: 1 native search)
                    var popupUp = false
                    for (c in CTA_LABELS) {
                        val f2 = try { rootInActiveWindow?.findAccessibilityNodeInfosByText(c) } catch (_: Throwable) { null }
                        if (f2 != null && f2.any { nn -> (nn.text ?: nn.contentDescription)?.toString()?.trim()?.equals(c, true) == true }) { popupUp = true; break }
                    }
                    if (popupUp) {
                        pendingConfirmUntil = System.currentTimeMillis() + 9_000L
                        confirmDone = false
                        handler.removeCallbacks(ctaHunter)
                        handler.post(ctaHunter)   // ตัดสินทันที ไม่รอ 10ms
                    } else {
                        tapAt(a)
                        if (now - lastFlashLogAt > 1_000L) { lastFlashLogAt = now; LogStore.add("FLASH tap (ຄ້ອນແຕະ 50ms)") }
                    }
                }
            }
            handler.postDelayed(this, FLASH_MS)
        }
    }

    private val ctaHunter: Runnable = object : Runnable {
        override fun run() {
            if (confirmDone) return
            if (System.currentTimeMillis() > pendingConfirmUntil) { confirmDone = true; return }
            try {
                val root = rootInActiveWindow
                if (root != null) {
                    for (cta in CTA_LABELS) {
                    val found = root.findAccessibilityNodeInfosByText(cta)
                    if (found != null) {
                        for (n in found) {
                            val l = ((n.text ?: n.contentDescription)?.toString() ?: "").trim()
                            if (l.isEmpty() || l.length > 24) continue
                            if (!l.equals(cta, true)) continue
                            val cr = Rect(); n.getBoundsInScreen(cr)
                            if (cr.width() > 40 && cr.height() > 30) { ctaRect = cr; ctaRectAt = System.currentTimeMillis() }
                            if (ctaFiredAt > 0L) {
                                // ດານ 1 (spec 120ms) ຍິງໄປແລ້ວ — ໃຫ້ເວລາຜ່ານ 80ms ກວ່າຈະຕັດສິນ:
                                // ຜ່ານໄປແລ້ວຍັງເຫັນປຸ່ມ = ຍິງບໍ່ເຂົ້າຈິງ → ດານ 2 ຕົວສຳຮອງກົດຕື່ມ (ຄັ້ງດຽວ, ເຫັນປຸ່ມຈິງກ່ອນກົດ)
                                if (System.currentTimeMillis() - ctaFiredAt < CTA_GRACE_MS) {
                                    handler.postDelayed(this, CTA_HUNT_MS); return
                                }
                            }
                            if (flashActive()) {
                                // Flash Strike: ອ່ານລາຄາຈາກ popup (ຊັ້ນຕື້ນ ອ່ານໄວ) ແລ້ວຕັດສິນ
                                val pbox = cardAround(n)
                                val pfare = PriceParser.pick(pbox.priceTexts)
                                val ptxt = pbox.text
                                val filtersActive = Cfg.minFare > 0L || Cfg.maxFare < Long.MAX_VALUE || Cfg.maxDistanceKm > 0
                                val priceBad = filtersActive && (pfare == null || pfare.tier < PriceParser.TIER_FORMATTED)
                                if (priceBad || (pfare != null && pfare.tier >= PriceParser.TIER_FORMATTED &&
                                        (pfare.price < Cfg.minFare || pfare.price > Cfg.maxFare ||
                                         (PriceParser.pickupKm(ptxt)?.let { Cfg.maxDistanceKm > 0 && it > Cfg.maxDistanceKm } == true)))) {
                                    val dnow = System.currentTimeMillis()
                                    if (dnow - lastDeclineLogAt > 1_000L) { lastDeclineLogAt = dnow; LogStore.add("DECLINE ₭${fmt(pfare?.price ?: 0L)} < ເກນ — ກົດ X ປິດ popup") }
                                    // X-tap ຄັ້ງກ່ອນບໍ່ໄດ້ຜົນ (popup ຍັງໂຜ່ອອີກ) → ລ້າງພິກັດ X ເກົ່າໃຫ້ declineByX ຄົ້ນ/ຮຽນຮູ້ໃໝ່
                                    if (lastDeclineAt > 0L && dnow - lastDeclineAt < 3_000L) {
                                        flashXRect = null
                                    }
                                    lastDeclineAt = dnow
                                    if (declineByX(n)) { confirmDone = true; pendingConfirmUntil = 0L; ctaSpecTappedAt = 0L; return }
                                    if (dnow - lastDeclineLogAt > 1_000L) { lastDeclineLogAt = dnow; LogStore.add("DECLINE: X ຍັງບໍ່ປິດ popup — ລອງໃໝ່ຮອບໜ້າ") }
                                    confirmDone = true; pendingConfirmUntil = 0L; ctaSpecTappedAt = 0L
                                    return
                                }
                                lastStrikeAt = System.currentTimeMillis()
                                LogStore.add("STRIKE ₭${fmt(pfare?.price ?: 0L)} ✓ ກົດຍືນຢັນ")
                            }
                            // ทางเร็ว: ACTION_CLICK บนตัวเองหรือ ancestor ที่ clickable
                            var cur: AccessibilityNodeInfo? = n
                            var d = 0
                            while (cur != null && d < 5) {
                                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                    confirmDone = true
                                    ctaFiredAt = System.currentTimeMillis()
                                    ctaSpecDelayMs = (ctaFiredAt - lastClickAt - 25L).coerceIn(90L, 350L)   // เรียนจังหวะ: รอบหน้ายิงก่อนถึงจุดนี้ 25ms
                                    pendingConfirmUntil = 0L
                                    LogStore.add("CTA FAST CLICKED +${System.currentTimeMillis() - lastClickAt}ms (เรียนจังหวะ→spec ${ctaSpecDelayMs}ms)")
                                    return
                                }
                                cur = cur.parent
                                d++
                            }
                            // ປຸ່ມຕ້ອງເປັນປຸ່ມກົດໄດ້ຈິງ ຈຶ່ງແຕະດ້ວຍ gesture (ກັນແຕະຊື່ໜ້າ/ຂໍ້ຄວາມທົ່ວໄປ)
                            if (n.isClickable || hasClickableAncestor(n)) {
                            // ทางสำรอง: แตะจุดกลางปุ่มด้วย gesture (สั้น 30ms)
                            val r = Rect()
                            n.getBoundsInScreen(r)
                            if (r.width() > 0 && r.height() > 0) {
                                val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
                                val g = GestureDescription.Builder()
                                    .addStroke(GestureDescription.StrokeDescription(path, 0, 12))
                                    .build()
                                if (dispatchGesture(g, null, null)) {
                                    confirmDone = true
                                    ctaFiredAt = System.currentTimeMillis()
                                    ctaSpecDelayMs = (ctaFiredAt - lastClickAt - 25L).coerceIn(90L, 350L)   // เรียนจังหวะ
                                    pendingConfirmUntil = 0L
                                    LogStore.add("CTA FAST TAP +${System.currentTimeMillis() - lastClickAt}ms")
                                    return
                                }
                            }
                            }
                        }
                    }
                    }
                }
            } catch (_: Throwable) {
            }
            // ແຕະພະນານາມໄປແລ້ວ + ບໍ່ເຫັນ CTA ອີກ ~450ms = popup ສຳເລັດແລ້ວ (ຫຼື ບໍ່ເຄຍມີ) → ປິດງານນີ້ ກັບພ້ອມອໍເດີໃໝ່
            // (มาถึงจุดนี้เมื่อ tick นี้หา CTA ไม่เจอ — ทุก success path return ก่อนถึงบรรทัดนี้)
            if (ctaSpecTappedAt > 0L && System.currentTimeMillis() - ctaSpecTappedAt > 450L) {
                confirmDone = true
                // hunter ກວ່າງມາ +450ms ແລ້ວບໍ່ເຫັນ CTA = popup ປິດແນ່ນອນ — ເປີດໂຫດລ່າອໍເດີໃໝ່ໄວຂຶ້ນ
                // (ເດີມປິດ 2 ວິ = ບອດຕາບອດ ~2 ວິ ຫຼັງສຳເລັດ, ເສຍອໍເດີໃຫ້ຄູ່ແຂ່ງຕອນແຍ່ງຊ່ວງລົບລ້າງ) — ເຫຼືອໄວ້ 400ms ໃຫ້ sheet ຊ້າໆ ທີ່ອາດຕາມມາ
                pendingConfirmUntil = System.currentTimeMillis() + 400L
                ctaSpecDelayMs = (ctaSpecDelayMs - 15L).coerceIn(90L, 350L)   // ດານ 1 ສຳເລັດ = popup ພ້ອມກ່ອນນີ້ → ລອງຍິງໄວຂຶ້ນອີກ 15ms
                ctaSpecTappedAt = 0L
                LogStore.add("CTA assumed done +${System.currentTimeMillis() - lastClickAt}ms (spec → เร็วขึ้นเป็น ${ctaSpecDelayMs}ms)")
                return
            }
            handler.postDelayed(this, CTA_HUNT_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        LogStore.init(this)
        Cfg.init(this)
        try {
            serviceInfo = serviceInfo?.apply {
                notificationTimeout = 0
                eventTypes = eventTypes or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            }
        } catch (_: Throwable) {
        }
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) } catch (_: Throwable) {}
        try { PriceParser.warmUp() } catch (_: Throwable) {}
        handler.postDelayed({ try { rootInActiveWindow?.findAccessibilityNodeInfosByText(PROBE_PRIMARY) } catch (_: Throwable) {} }, 300L)
        LogStore.add("service connected | build=2026-12-06.18 | target=${Cfg.TARGET_PKG} minFare=${Cfg.minFare} dryRun=${Cfg.dryRun} | evtTimeout=${serviceInfo?.notificationTimeout}")
        CtrlServer.start(this)
        if (Cfg.backendToken.isEmpty()) {
            LogStore.add("LOCKED: ยังไม่ได้ล็อกอิน — บอทเริ่มรับออเดอร์ได้หลังล็อกอินผ่าน Backend API")
        }
        handler.postDelayed(authTick, 20_000L)
        // notification สถานะสด: สร้าง channel + โพสต์ครั้งแรกทันที (หลังจากนี้อัปเดตผ่าน pollHammer ทุก ~3 วิ)
        notifBaseAt = System.currentTimeMillis()
        try { createStatusChannel() } catch (_: Throwable) {}
        postStatusNotif(notifBaseAt)
        // Flash Strike: โหลดพิกัดที่จำไว้ข้ามรีสตาร์ท + เริ่มลูปค้อนแตะ (self-suspend เมื่อ !Cfg.flash)
        flashRect = parseRect(Cfg.flashAcceptRect)
        if (flashRect != null) flashRectAt = System.currentTimeMillis()   // restart = ต่ออายุ lease 30 นาที
        flashXRect = parseRect(Cfg.flashXRect)
        if (flashXRect != null) flashXRectAt = System.currentTimeMillis()
        if (ctaRect == null) ctaRect = parseRect(Cfg.flashCtaRect)
        burstStartAt = System.currentTimeMillis()   // กัน log "+epoch ms" เมื่อคลิกทางค้อนค้นหาก่อนมี event ใดๆ
        handler.postDelayed(flashHammer, 1_000L)
        handler.postDelayed(pollHammer, 1_500L)   // ค้อนค้นหา 25ms — ผู้ชิงปุ่มຍອມຮັບไม่ต้องรอ event
        // NetBubble: แสดงปุ่มลอยเช็คเน็ตเฉพาะเมื่อเปิดไว้ (default ปิด — ไม่มี window/thread เพิ่ม)
        if (Cfg.netBubble) NetBubble.show(this)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        NetBubble.hide()   // กัน leak window overlay
        handler.removeCallbacks(authTick)
        handler.removeCallbacks(ctaHunter)
        handler.removeCallbacks(ctaSpecTap)
        handler.removeCallbacks(flashHammer)
        handler.removeCallbacks(pollHammer)
        // Flash Strike: persist พิกัดที่จำไว้ก่อนดับ (จุด save เดียวกลาง hot path — ตาม design)
        Cfg.flashAcceptRect = rectStr(flashRect)
        Cfg.flashCtaRect = rectStr(ctaRect)
        Cfg.flashXRect = rectStr(flashXRect)
        Cfg.save(this)
        CtrlServer.stop()
        LogStore.add("service unbound")
        recThread.quitSafely()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        NetBubble.hide()   // กัน leak window overlay
        handler.removeCallbacks(authTick)
        handler.removeCallbacks(ctaHunter)
        handler.removeCallbacks(ctaSpecTap)
        handler.removeCallbacks(flashHammer)
        handler.removeCallbacks(pollHammer)
        recThread.quitSafely()
        CtrlServer.stop()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    /**
     * บันทึก UI tree ลงไฟล์เมื่อหน้าจอเปลี่ยน (เก็บ 40 ไฟล์ล่าสุด)
     * จำกัดสูงสุด 1 ครั้ง / 2 วิ — เดินต้นไม้ + เขียนไฟล์บน thread แยก (kokbot-rec) ไม่หน่วง main thread
     */
    private fun maybeRecord() {
        if (!Cfg.record) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastRecAt < 2000L) return
        lastRecAt = nowMs
        try {
            recHandler.post {
                try {
                    val rootNode = rootInActiveWindow ?: return@post
                    val sb = StringBuilder()
                    dumpNode(rootNode, 0, sb)
                    if (sb.length < 80) return@post
                    val h = sb.toString().hashCode()
                    if (h == lastUiHash) return@post
                    lastUiHash = h
                    val dir = File(filesDir, "ui")
                    if (!dir.exists()) dir.mkdirs()
                    val f = File(dir, "ui_" + System.currentTimeMillis() + ".txt")
                    f.writeText(sb.toString())
                    recCount++
                    val all = dir.listFiles()
                    if (all != null && all.size > 40) {
                        all.sortedBy { x -> x.name }.take(all.size - 40).forEach { x -> x.delete() }
                    }
                } catch (t: Throwable) {
                    LogStore.add("record fail: " + t.message)
                }
            }
        } catch (_: Throwable) {
        }
    }

    // ---------- core ----------

    private fun scan(root: AccessibilityNodeInfo?) {
        if (root == null || !Cfg.enabled) return
        // ล็อกการใช้งาน: ต้องล็อกอินผ่าน Backend API ก่อน ไม่งั้นไม่สแกน/ไม่กดเลย
        if (Cfg.backendToken.isEmpty()) {
            val nowL = System.currentTimeMillis()
            if (nowL - lastLoginWarnAt > 60_000L) {
                lastLoginWarnAt = nowL
                LogStore.add("LOCKED: กรุณาล็อกอิน (Backend API) ก่อนจึงจะรับออเดอร์ได้")
            }
            return
        }
        if (flashActive()) return   // Flash พร้อมใช้ (มีพิกัด) = ค้อนแตะ+ctaHunter เป็นผู้กดเดียว ไม่สแกนแย่ง; ยังไม่มีพิกัด = โหมดปกติทำงานแทน
        val now = System.currentTimeMillis()

        // ── ช่วงรอยืนยัน CTA: งดงานหนักทั้งหมด (walk ทั้งจอกิน main thread → ctaHunter/แตะพรีดิกท์โดนเลื่อน ~300ms) ──
        //    นักล่า ctaHunter คือผู้รับผิดชอบหลัก; backstop เปิดเมื่อเลย 400ms; ปลดล็อกกดซ้ำเมื่อเลย 600ms
        if (now < pendingConfirmUntil) {
            if (now - confirmAt > 400L) { tryConfirmDialog(root); tryCtaConfirm(root) }
            if (now - confirmAt > 600L) {
                val stillAccept = probePrimary(root)
                val hasCta = CTA_LABELS.any { c -> try { root.findAccessibilityNodeInfosByText(c)?.any { nn -> (nn.text ?: nn.contentDescription)?.toString()?.trim()?.equals(c, true) == true } ?: false } catch (_: Throwable) { false } }
                if (stillAccept && !hasCta) {
                    pendingConfirmUntil = 0L
                    confirmDone = true
                    ctaFiredAt = 0L
                    lastXTryAt = 0L
                    cardMem = null   // ອໍເດີໝົດອາຍຸ/ຖືກແຍກງາມ — ລ້າງຄວາມຈຳລາຄາກັນອ່ານກາດຂ້າງຄຽງ (ກົດມັ່ນ)
                    LogStore.add("RETRY: ກົດບໍ່ເຂົ້າ — ປົດລັອກໃຫ້ກົດໃໝ່")
                }
            }
            return
        }

        // งานประจำรอบ — ไม่ต้องทำทุกสแกน (ประหยัดเวลา main thread); ข้ามช่วง hot window (การ์ดกำลังมา — โฟกัสความเร็ว)
        if (now - lastPurgeAt > 1_000L) { lastPurgeAt = now; purgeSeen() }
        if (now - burstStartAt >= WATCH_WINDOW_MS) {
            if (now - lastCancelCheckAt > 400L) { lastCancelCheckAt = now; detectCustomerCancel(root) }
        }

        // ── โปรบ + พยายามกดแบบเร็วในรอบเดียว (native search คำละ 1 ครั้ง — ไม่ค้นซ้ำ) ──
        val inConfirm = now < pendingConfirmUntil
        val hotWindow = now - burstStartAt < WATCH_WINDOW_MS
        var go = acceptFast(root, now) != R_MISS
        skipLog("DBG scan go=$go hot=$hotWindow fullGap=${now - lastFullScanAt}")
        if (go && !probeWasTrue) firstSightAt = now
        probeWasTrue = go
        // ตัวรอง: ไม่เห็นปุ่ม → บังคับสแกนเต็มทุก ~800ms (button-driven scan เบาแล้ว — ไม่ต้องรอ hot window หมด
        //  เพราะแอป emit event แทบไม่เด็ด เช่น countdown บนการ์ด → gate เก่าปิดสแกนเต็มตลอด)
        if (!go && now - lastFullScanAt > 800L) { lastFullScanAt = now; go = true }
        if (!go) {
            scheduleWatch()
            if (inConfirm) { tryConfirmDialog(root); tryCtaConfirm(root) }
            if (inConfirm && System.currentTimeMillis() - confirmAt > 600L) {
                // gesture อาจไปไม่ถึง: ปุ่มຍອມຮັບ/Accept ยังโผล่อยู่ + ไม่มี CTA popup = คลิกไม่เข้า → ปลดล็อกให้ลองใหม่
                val stillAccept = probePrimary(root)
                val hasCta = CTA_LABELS.any { c -> try { root.findAccessibilityNodeInfosByText(c)?.any { nn -> (nn.text ?: nn.contentDescription)?.toString()?.trim()?.equals(c, true) == true } ?: false } catch (_: Throwable) { false } }
                if (stillAccept && !hasCta) {
                    pendingConfirmUntil = 0L
                    confirmDone = true
                    ctaFiredAt = 0L
                    lastXTryAt = 0L
                    cardMem = null   // ອໍເດີໝົດອາຍຸ/ຖືກແຍກງາມ — ລ້າງຄວາມຈຳລາຄາກັນອ່ານກາດຂ້າງຄຽງ (ກົດມັ່ນ)
                    LogStore.add("RETRY: ກົດບໍ່ເຂົ້າ — ປົດລັອກໃຫ້ກົດໃໝ່")
                }
            }
            return
        }

        // ── เส้นทางหลัก (button-driven): หาปุ่มຍອມຮັບ/Accept ก่อน แล้วอ่านราคาจากการ์ดรอบปุ่มเท่านั้น
        //    (แบบเดิมเดินหา "เลขคล้ายราคา" ทั้งจอ แล้วไป associate กับปุ่ม = ไปกดด้วยเลขยอดรวม 453,950 บน dashboard)
        val button = findAcceptButtons(root).firstOrNull()
        skipLog("DBG btn=" + (if (button == null) "null" else (button.contentDescription ?: button.text ?: "?").toString()))
        if (button == null) {
            tryConfirmDialog(root)
            tryCtaConfirm(root)
            recoverIfStuck(root)
            return
        }
        val label = (button.text ?: button.contentDescription ?: "?").toString()
        val box = cardAround(button)
        val cardTxt = box.text
        val fare = PriceParser.pick(box.priceTexts)
        if (fare == null) { skipLog("BUTTON seen but no price — ບໍ່ເຫັນລາຄາໃນກາດອໍເດີ") }
        if (fare != null) {
            val price = fare.price
            val priceFilterActive = Cfg.minFare > 0L || Cfg.maxFare < Long.MAX_VALUE
            var ok = true
            if (priceFilterActive && fare.tier < PriceParser.TIER_FORMATTED) ok = false
            if (priceFilterActive && box.tightText.isEmpty()) ok = false
            if (price < Cfg.minFare || price > Cfg.maxFare) ok = false
            if (ok && Cfg.zones.isNotEmpty() && Cfg.zones.none { cardTxt.contains(it, true) }) { skipLog("SKIP zone ₭${fmt(price)}"); ok = false }
            val pick = PriceParser.pickupKm(box.tightText) ?: PriceParser.pickupKm(cardTxt)
            if (ok && pick != null && Cfg.maxDistanceKm > 0 && pick > Cfg.maxDistanceKm) { LogStore.add("SKIP far pickup ${pick}km > ${Cfg.maxDistanceKm} (₭${fmt(price)})"); ok = false }
            val dist = PriceParser.distanceKm(box.tightText) ?: PriceParser.distanceKm(cardTxt)
            if (ok && dist != null && dist >= 0.5 && Cfg.minPerKm > 0 && (price / dist).toLong() < Cfg.minPerKm) ok = false
            if (ok && dist != null && Cfg.minKm > 0 && dist < Cfg.minKm) { LogStore.add("SKIP short ${dist}km < ${Cfg.minKm}km (${fmt(price)})"); ok = false }
            if (ok) {
                val sig = signature(box.node, price, cardTxt)
                if (declined[sig]?.let { it > now } == true) { skipLog("SKIP declined sig=$sig (ກາດຜີທີ່ປິດ X ໄປແລ້ວ)"); return }
                if (!seen.containsKey(sig)) {
                    if (!rateOk()) {
                        if (now - lastRateLogAt > 1_000L) { lastRateLogAt = now; LogStore.add("RATE LIMIT hit, skip ${fmt(price)}") }
                        return
                    }
                    if (Cfg.dryRun) { seen[sig] = System.currentTimeMillis(); LogStore.add("DRY-RUN would click [$label] price=${fmt(price)}"); return }
                    if (tapFast(button)) {
                        seen[sig] = System.currentTimeMillis()
                        lastClickSig = sig
                        lastClickAt = System.currentTimeMillis()
                        LogStore.clickCount++
                        val fr = Rect(); button.getBoundsInScreen(fr)
                        if (fr.width() > 40 && fr.height() > 30) {
                            flashRect = fr; flashRectAt = System.currentTimeMillis()
                            Cfg.flashAcceptRect = rectStr(fr)
                        }
                        pendingConfirmUntil = System.currentTimeMillis() + 9_000L
                        LogStore.add("CLICKED [$label] price=${fmt(price)} sig=$sig")
                        confirmAt = lastClickAt
                        confirmDone = false
                        ctaSpecTappedAt = 0L
                        ctaFiredAt = 0L
                        pendingConfirmUntil = maxOf(pendingConfirmUntil, confirmAt + 7000L)
                        handler.removeCallbacks(ctaHunter)
                        handler.postDelayed(ctaHunter, 10L)
                        handler.removeCallbacks(ctaSpecTap)
                        handler.postDelayed(ctaSpecTap, ctaSpecDelayMs)
                        LogStore.event(listOf(lastClickAt.toString(), price.toString(), (dist ?: 0.0).toString(), label.filter { it.code >= 32 }, sig).joinToString(9.toChar().toString()))
                    }
                    else if (now - lastFailLogAt > 1_000L) { lastFailLogAt = now; LogStore.add("CLICK FAILED [$label] price=${fmt(price)} (ຈະລອງໃໝ່ຮອບໜ້າ)") }
                }
            }
        }
    }

    /**
     * เส้นทางเร็วสุด: หาปุ่มຍອມຮັບด้วย native search แล้วอ่านการ์ดรอบปุ่ม + กดในรอบเดียว
     * อ่านราคา/ระยะแค่จากบริเวณการ์ดรอบปุ่ม (ปีนขึ้นทีละชั้น ≤ CARD_CLIMB_MAX) — ไม่เดินต้นไม้ทั้งจอ
     * คืน R_CLICKED เมื่อจัดการแล้ว (กดสำเร็จ/โดน rate limit), R_SEEN เห็นปุ่มแต่ยังไม่ได้กด, R_MISS ไม่เห็นปุ่ม
     */
    private fun acceptFast(root: AccessibilityNodeInfo, now: Long): Int {
        var seenBtn = false
        for (kw in PROBE_KEYWORDS) {
            val found = try { root.findAccessibilityNodeInfosByText(kw) } catch (_: Throwable) { null } ?: continue
            for (n in found) {
                val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
                if (label.isEmpty() || label.length > 24) continue
                if (!label.equals(kw, true)) continue
                if (!probeWasTrue) firstSightAt = now
                seenBtn = true

                val box = cardAround(n)
                val cardTxt = box.text
                val fare = PriceParser.pick(box.priceTexts) ?: continue
                val price = fare.price
                val priceFilterActive = Cfg.minFare > 0L || Cfg.maxFare < Long.MAX_VALUE
                if (priceFilterActive && fare.tier < PriceParser.TIER_FORMATTED) {
                    skipLog("SKIP weak price t${fare.tier} ₭${fmt(price)} — ບໍ່ມີລາຄາ ₭/ຕົວຄັ່ນຫຼັກພັນຊັດເຈນ")
                    continue
                }
                if (priceFilterActive && box.tightText.isEmpty()) {
                    skipLog("SKIP no tight card box — ໃຫ້ເສັ້ນທາງຫຼັກກວດລາຄາຕໍ່")
                    continue
                }
                if (price < Cfg.minFare) { skipLog("SKIP low ₭${fmt(price)} < min ₭${fmt(Cfg.minFare)} (t${fare.tier})"); continue }
                if (price > Cfg.maxFare) { skipLog("SKIP high ₭${fmt(price)} > max ₭${fmt(Cfg.maxFare)} (t${fare.tier})"); continue }
                if (Cfg.zones.isNotEmpty() && Cfg.zones.none { cardTxt.contains(it, true) }) { skipLog("SKIP zone ₭${fmt(price)}"); continue }
                val dist = PriceParser.distanceKm(box.tightText) ?: PriceParser.distanceKm(cardTxt)
                val pick = PriceParser.pickupKm(box.tightText) ?: PriceParser.pickupKm(cardTxt)
                if (pick != null && Cfg.maxDistanceKm > 0 && pick > Cfg.maxDistanceKm) {
                    skipLog("SKIP far pickup ${pick}km > ${Cfg.maxDistanceKm} (₭${fmt(price)})")
                    continue
                }
                if (dist != null && dist >= 0.5 && Cfg.minPerKm > 0 && (price / dist).toLong() < Cfg.minPerKm) continue
                if (dist != null && Cfg.minKm > 0 && dist < Cfg.minKm) continue

                val sig = signature(box.node, price, cardTxt)
                if (declined[sig]?.let { it > now } == true) continue   // ກາດຜີ: ປິດ popup ໄປແລ້ວ — ຫ້າມຂໍອີກ
                if (seen.containsKey(sig)) continue
                LogStore.seenCount++

                // ยังไม่จำลายเซ็นจนกว่าจะกดสำเร็จ — กดไม่เข้า รอบสแกนถัดไปต้องลองใหม่ได้
                if (!rateOk()) {
                    if (now - lastRateLogAt > 1_000L) {
                        lastRateLogAt = now
                        LogStore.add("RATE LIMIT (fast) — ລໍຖ້າ cooldown ${Cfg.cooldownMs}ms")
                    }
                    return R_CLICKED
                }
                if (Cfg.dryRun) {
                    seen[sig] = now
                    LogStore.add("DRY-RUN fast [$label] ₭${fmt(price)}")
                    continue
                }
                if (tapFast(n)) {
                    seen[sig] = System.currentTimeMillis()
                    lastClickSig = sig
                    lastClickAt = System.currentTimeMillis()
                    LogStore.clickCount++
                    val fr = Rect(); n.getBoundsInScreen(fr)
                    if (fr.width() > 40 && fr.height() > 30) {
                        flashRect = fr; flashRectAt = System.currentTimeMillis()
                        Cfg.flashAcceptRect = rectStr(fr)
                    }
                    val sight = if (firstSightAt > 0L) (lastClickAt - firstSightAt).toString() + "ms ຫຼັງເຫັນປຸ່ມ" else "?"
                    LogStore.add("ACCEPT FAST CLICKED [$label] ₭${fmt(price)} t${fare.tier} +$sight · ${lastClickAt - burstStartAt}ms ຫຼັງ event ແຣກໜ້າ")
                    confirmAt = lastClickAt
                    confirmDone = false
                    ctaSpecTappedAt = 0L
                    ctaFiredAt = 0L
                    pendingConfirmUntil = lastClickAt + 9_000L
                    pendingConfirmUntil = maxOf(pendingConfirmUntil, confirmAt + 7000L)
                    handler.removeCallbacks(ctaHunter)
                    handler.postDelayed(ctaHunter, 10L)
                    handler.removeCallbacks(ctaSpecTap)
                    handler.postDelayed(ctaSpecTap, ctaSpecDelayMs)
                    LogStore.event(
                        listOf(
                            lastClickAt.toString(),
                            price.toString(),
                            (dist ?: 0.0).toString(),
                            label.filter { it.code >= 32 },
                            sig
                        ).joinToString(9.toChar().toString())
                    )
                    return R_CLICKED
                } else {
                    if (now - lastFailLogAt > 1_000L) {
                        lastFailLogAt = now
                        LogStore.add("CLICK FAILED fast (ຈະລອງໃໝ່ຮອບໜ້າ)")
                    }
                }
            }
        }
        return if (seenBtn) R_SEEN else R_MISS
    }

    /**
     * Turbo: ກົດທັນທີເມື່ອມີອໍເດີ — ຄົ້ນປຸ່ມ ຍອມຮັບ ຄັ້ງດຽວ ກວດລາຄາຈາກກ່ອງແຄບຮອບປຸ່ມ
     * (ນະ ລາຄາຂັ້ນຕ້ອງມີ ₭ ຫຼື ຕົວຄັ່ນຫຼັກພັນ) ແລ້ວກົດເລີຍ — ໃຊ້ຄ່າ minFare/maxFare/minKm/maxDistanceKm ທີ່ຜູ້ໃຊ້ຕັ້ງ
     * ຖ້າບໍ່ຜ່ານ ຈະປ່ອຍໃຫ້ເສັ້ນທາງປົກກະຕິ (scheduler + acceptFast) ຈັດການຕໍ່
     */
    private fun turboClick(now: Long) {
        try {
            if (Cfg.backendToken.isEmpty()) return   // ประตูล็อกอินเหมือนเดิม
            val root = rootInActiveWindow ?: return
            for (kw in listOf(PROBE_PRIMARY)) {
            val found = root.findAccessibilityNodeInfosByText(kw) ?: continue
            for (n in found) {
                if (tryButton(n, kw, now)) return   // ກົດໜຶ່ງຄັ້ງຕໍ່ event ໜຶ່ງອັນພຽງພໍ
            }
            }
            // native search มองไม่เห็นปุ่มบนต้นไม้ลึก (depth 26) → ใช้ path ที่จำไว้ หรือ walk (throttle 120ms)
            // walk คืน "ทุกปุ่ม" — ลองทีละใบจนมีใบที่กดได้ (การ์ดผีโดนบัญชีดำข้าม → การ์ดใหม่ได้คิวทันที)
            val btns = walkFindThrottled(root, now).ifEmpty { listOfNotNull(memBtn(root)) }
            skipLog("DBG turbo fb=" + (if (btns.isEmpty()) "null" else "hit(${btns.size})"))
            for (btn in btns) {
                val lbl = (btn.text ?: btn.contentDescription)?.toString()?.trim() ?: ""
                if (tryButton(btn, lbl, now)) return
            }
        } catch (_: Throwable) {
        }
    }

    /** ลองกดปุ่มรับ 1 ปุ่ม — อ่านราคา/ระยะ (mem → cardAround) + ฟิลเตอร์ชุดเดียวกับ acceptFast
     *  คืน true = จบ event นี้ (กดสำเร็จ / dry-run / rate-limit), false = ไม่ใช่ปุ่มที่ผ่านเงื่อนไข → ลองตัวถัดไป */
    private fun tryButton(n: AccessibilityNodeInfo, kw: String, now: Long): Boolean {
        val l = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
        gateLog("try", "TRY l=[$l] kw=[$kw] click=${n.isClickable}")
        if (l.isEmpty() || l.length > 24 || !l.equals(kw, true)) { gateLog("label", "GATE label l=[$l] kw=[$kw]"); return false }
        if (!n.isClickable && !hasClickableAncestor(n)) { gateLog("clickable", "GATE clickable l=[$l]"); return false }
        val broot = buttonRoot(n)

        // ── อ่านราคา/ระยะ: ทางจำตำแหน่งก่อน (เร็ว ~8 IPC) ถ้าพลาด → cardAround เต็ม ──
        val mem = cardMem
        val memOk = mem != null && now - mem.at < 1_800_000L
        var priceTexts: List<String>? = null
        var distText: String? = null
        var box: CardBox? = null
        if (memOk && mem != null) {
            val mr = memRead(broot, mem)
            if (mr != null) { priceTexts = listOf(mr.first); distText = mr.second }
        }
        if (priceTexts == null) {
            box = cardAround(broot)
            if (box.tightText.isEmpty()) { skipLog("DBG tryBtn no-tight kw=$kw"); return false }
            priceTexts = box.priceTexts
        }
        val fare = PriceParser.pick(priceTexts)
        if (fare == null) { skipLog("DBG tryBtn no-fare kw=$kw"); return false }
        if (fare.tier < PriceParser.TIER_FORMATTED) { gateLog("tier", "GATE tier t${fare.tier} ₭${fmt(fare.price)}"); return false }
        val price = fare.price
        if (price < Cfg.minFare) { gateLog("lowfare", "GATE lowfare ₭${fmt(price)} < ${Cfg.minFare}"); return false }
        if (price > Cfg.maxFare) { gateLog("highfare", "GATE highfare ₭${fmt(price)} > ${Cfg.maxFare}"); return false }
        val bothText = distText ?: box?.text ?: ""
        val pick = PriceParser.pickupKm(bothText)
        if (pick != null && Cfg.maxDistanceKm > 0 && pick > Cfg.maxDistanceKm) { gateLog("farpickup", "GATE farpickup ${pick}km > ${Cfg.maxDistanceKm}"); return false }
        val dist = PriceParser.distanceKm(bothText)
        if (dist != null && Cfg.minKm > 0 && dist < Cfg.minKm) { gateLog("shortdist", "GATE shortdist ${dist}km < ${Cfg.minKm}"); return false }

        val sig = signature(box?.node ?: broot, price, bothText)
        if (declined[sig]?.let { it > now } == true) { gateLog("declined", "GATE declined sig=[$sig] — ກາດຜີທີ່ປິດ X ໄປແລ້ວ"); return false }
        if (seen.containsKey(sig)) { gateLog("seen", "GATE seen sig=[$sig]"); return false }
        skipLog("DBG tryBtn pass ₭${fmt(price)} kw=$kw")
        if (!rateOk()) { gateLog("rateok", "GATE rateok n=${clickTimes.size}/${Cfg.maxPerMinute} cd=${now - (clickTimes.lastOrNull() ?: 0L)}/${Cfg.cooldownMs} ₭${fmt(price)}"); return true }
        if (Cfg.dryRun) {
            seen[sig] = now
            LogStore.add("TURBO dry-run ₭${fmt(price)} t${fare.tier}")
            return true
        }
        if (tapFast(broot)) {
            seen[sig] = System.currentTimeMillis()
            lastClickSig = sig
            lastClickAt = System.currentTimeMillis()
            LogStore.clickCount++
            val fr = Rect(); broot.getBoundsInScreen(fr)
            if (fr.width() > 40 && fr.height() > 30) {
                flashRect = fr; flashRectAt = System.currentTimeMillis()
                Cfg.flashAcceptRect = rectStr(fr)
            }
            if (memOk && box == null) LogStore.add("TURBO CLICKED[mem] ₭${fmt(price)} t${fare.tier} +${lastClickAt - burstStartAt}ms ຫຼັງ event ແຣກໜ້າ")
            else LogStore.add("TURBO CLICKED ₭${fmt(price)} t${fare.tier} +${lastClickAt - burstStartAt}ms ຫຼັງ event ແຣກໜ້າ")
            confirmAt = lastClickAt
            confirmDone = false
            ctaSpecTappedAt = 0L
            ctaFiredAt = 0L
            pendingConfirmUntil = lastClickAt + 9_000L
            pendingConfirmUntil = maxOf(pendingConfirmUntil, confirmAt + 7000L)
            handler.removeCallbacks(ctaHunter)
            handler.postDelayed(ctaHunter, 10L)
            handler.removeCallbacks(ctaSpecTap)
            handler.postDelayed(ctaSpecTap, ctaSpecDelayMs)
            LogStore.add("SPEC armed +${ctaSpecDelayMs}ms")
            if (box != null) rememberCard(broot, box)
            // จำตำแหน่งปุ่มไว้ใช้รอบหน้า — native search มองไม่เห็นปุ่มบนต้นไม้ลึก
            if (cardMem?.btnPath == null) {
                val rootNow = rootInActiveWindow
                if (rootNow != null) cardMem?.btnPath = pathFromRoot(rootNow, broot)
            }
        } else {
            val r = Rect(); broot.getBoundsInScreen(r)
            gateLog("tapfail", "GATE tapfail ₭${fmt(price)} click=${broot.isClickable} b=${r.width()}x${r.height()}")
        }
        return true
    }

    /** ปุ่มรับจาก path ที่จำไว้ — ต้องยังเป็นปุ่มຍອມຮັບ/Accept จริง (เช็ค label ใหม่ทุกครั้ง) */
    private fun memBtn(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val m = cardMem ?: return null
        val bp = m.btnPath ?: return null
        if (System.currentTimeMillis() - m.at > 1_800_000L) { cardMem = null; return null }
        val n = resolvePath(root, bp) ?: return null
        val l = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
        return if (PROBE_KEYWORDS.any { l.equals(it, true) }) n else null
    }

    private var lastWalkAt = 0L
    /** walk หาปุ่มรับ (throttle 120ms) — native search มองไม่เห็นบนต้นไม้ลึก; จำ path ปุ่มไว้ใช้รอบหน้า */
    private fun walkFindThrottled(root: AccessibilityNodeInfo, now: Long): List<AccessibilityNodeInfo> {
        if (now - lastWalkAt < 120L) return emptyList()
        lastWalkAt = now
        val btns = findAcceptButtons(root)
        lastBtnCount = btns.size
        if (btns.isEmpty()) return emptyList()
        // ถ้ายังไม่มี memory เลย สร้างแบบจำแค่ตำแหน่งปุ่ม (tightLevel=-1 → memRead ข้าม ไม่ล้าง cache)
        if (cardMem == null) {
            val bp = pathFromRoot(root, buttonRoot(btns.first()))
            if (bp != null) cardMem = CardMemory(-1, emptyList(), null, 0, 0, System.currentTimeMillis(), bp)
        }
        return btns
    }

    private fun clickableTarget(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p = n.parent
        var d = 0
        while (p != null && d < 4) {
            if (p.isClickable) return p
            p = p.parent; d++
        }
        return null
    }

    /** กดปุ่ม: performAction ก่อน (พิสูจน์แล้วบนเครื่อง owner) — gesture 12ms เป็นสำรองเมื่อไม่มี ancestor ที่ clickable */
    private fun tapFast(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent; depth++
        }
        return try {
            val r = Rect(); n.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, 12))
                    .build()
                dispatchGesture(g, null, null)
            } else false
        } catch (_: Throwable) { false }
    }

    private fun clickTarget(target: AccessibilityNodeInfo, n: AccessibilityNodeInfo): Boolean {
        if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return clickNode(n)
    }

    private fun skipLog(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastSkipLogAt < SKIP_LOG_MS) return
        lastSkipLogAt = now
        LogStore.add(msg)
    }

    /** DBG throttle แยกช่องต่อแท็ก (1500ms/แท็ก) — TRY/GATE ต้องเห็นทุกด่าน จึงไม่ใช้ช่องเดียวกับ skipLog */
    private val gateLogAt = HashMap<String, Long>()
    private fun gateLog(tag: String, msg: String) {
        val now = System.currentTimeMillis()
        if (now - (gateLogAt[tag] ?: 0L) < SKIP_LOG_MS) return
        gateLogAt[tag] = now
        LogStore.add(msg)
    }

    private class TextBag {
        val items = ArrayList<String>()
        var len = 0
        fun add(s: String?) {
            if (s == null || s.isBlank() || len >= MAX_CARD_TEXT) return
            items.add(s)
            len += s.length
        }
        fun text(): String = items.joinToString("") { it + "|" }
    }

    private fun collectTexts(node: AccessibilityNodeInfo, skip: AccessibilityNodeInfo?, out: TextBag, depth: Int) {
        if (depth > 8 || out.len >= MAX_CARD_TEXT) return
        out.add(node.text?.toString())
        out.add(node.contentDescription?.toString())
        for (i in 0 until min(node.childCount, 25)) {
            val c = node.getChild(i) ?: continue
            if (c == skip) continue
            collectTexts(c, null, out, depth + 1)
        }
    }

    private class CardBox(
        val node: AccessibilityNodeInfo,
        val priceTexts: List<String>,
        val text: String,
        val tightText: String,
        val tightNode: AccessibilityNodeInfo?,
        val tightLevel: Int
    )

    /** ปีนขึ้นทีละชั้น (≤ CARD_CLIMB_MAX) อ่านเฉพาะส่วนที่เพิ่มขึ้นของแต่ละชั้น (ไม่เดินซ้ำ)
     *  ชั้นแรกที่มี "ราคาชัดจัด" = ขอบเขตชั้นราคา (tightNode/tightLevel) — เจอแล้วหยุดปีนทันที (ประหยัด IPC)
     *  ไม่มีเลย → ใช้ทั้งการ์ด (tightLevel = -1, พฤติกรรมเดิม) */
    private fun cardAround(btn: AccessibilityNodeInfo): CardBox {
        val start = buttonRoot(btn)
        val bag = TextBag()
        collectTexts(start, null, bag, 0)
        // ປຸ່ມຮັບ 1 ປຸ່ມ ມີຄຳວ່າ "ຮັບ" ຢູ່ໃນຕົວມັນເອງ 2 ຊຸດ (contentDescription + ຂໍ້ຄວາມລູກ) — ນັບຄະແນນພື້ນຖານໄວ້ກ່ອນ
        // (ບັນທຶກ .7: ລືມຫັກນີ້ = ຖອຍທຸກກາດ = ບໍ່ກົດເລີຍ)
        val baseAccept = bag.items.count { it2 -> PROBE_KEYWORDS.any { it2.trim().equals(it, true) } }
        var tightItems: List<String>? = null
        var tightTxt = ""
        var tightNode: AccessibilityNodeInfo? = null
        var tightLevel = -1
        val bb = Rect(); start.getBoundsInScreen(bb)
        var inner = start
        var card: AccessibilityNodeInfo = start
        var level = 0
        while (level < CARD_CLIMB_MAX) {
            val parent = inner.parent ?: break
            // ກັນປີນອອກນອກກາດ: container ສູງຜິດປົກກະຕິກວ່າ 2200px / ຍືດເທິງຈາກປຸ່ມເກີນ 1800px = ລິດແລ້ວ
            val pb = Rect(); parent.getBoundsInScreen(pb)
            if (pb.height() > 2200 || bb.top - pb.top > 1800) break
            val before = ArrayList(bag.items)   // snapshot ก่อนเก็บชั้นนี้ — เผื่อต้องถอย
            card = parent
            collectTexts(parent, inner, bag, 0)
            // ຄຳວ່າ "ຮັບ" ເພີ່ມມາຈາກການປີນ (ເກີນຄະແນນພື້ນຖານຂອງປຸ່ມຕົນເອງ) = ເຫັນປຸ່ມຮັບຂອງກາດຂ້າງຄຽງ → ຖອຍ ຕັດຂໍ້ມູນຊັ້ນນີ້ທິງ
            if (bag.items.count { it2 -> PROBE_KEYWORDS.any { it2.trim().equals(it, true) } } >= baseAccept + 1) {
                bag.items.clear(); bag.items.addAll(before)
                bag.len = before.sumOf { it.length }
                card = inner
                break
            }
            if (tightItems == null && bag.items.any { PriceParser.hasStrongPrice(it) }) {
                tightItems = ArrayList(bag.items)
                tightTxt = bag.text()
                tightNode = parent
                tightLevel = level + 1
                break   // เจอกล่องราคาชัดจัดแล้ว — หยุดปีน (ประหยัด IPC)
            }
            inner = parent
            level++
        }
        // ── สำรอง "ลิสต์แบน" (RN flat list): บางหน้าจอไม่มีกล่องแม่ครอบแต่ละการ์ด — ข้อความทุกการ์ดเรียงชั้นเดียวกัน
        // ตัดเขตการ์ดของเราด้วยลำดับเอกสาร: ช่วงระหว่างปุ่ม Accept ก่อนหน้า → ปุ่มของเรา (field 7 ธ.ค.: 2 การ์ดซ้อน ₭199k หลุดเพราะ no-tight) ──
        var flatItems: List<String>? = null
        var flatTxt = ""
        var flatNode: AccessibilityNodeInfo? = null
        if (tightTxt.isEmpty()) {
            try {
                val listParent = card.parent ?: inner.parent
                if (listParent != null) {
                    val lb = Rect(); listParent.getBoundsInScreen(lb)
                    if (lb.height() > 0) {
                        val txts = ArrayList<String>()
                        val accIdx = ArrayList<Int>()          // ดัชนีใน txts ของโหนด "Accept" ที่เป็นปุ่มจริง
                        val accRects = ArrayList<Rect>()
                        walk(listParent, 0) { n ->
                            val t = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@walk
                            if (t.isBlank()) return@walk
                            val isAcc = t.length <= 24 && PROBE_KEYWORDS.any { t.equals(it, true) } && (n.isClickable || hasClickableAncestor(n))
                            txts.add(t)
                            if (isAcc) {
                                val r = Rect(); n.getBoundsInScreen(r)
                                accIdx.add(txts.size - 1); accRects.add(r)
                            }
                        }
                        val ours = accRects.indexOfFirst { it == bb }
                        if (ours >= 0) {
                            val ourIdx = accIdx[ours]
                            val from = if (ours > 0) accIdx[ours - 1] + 1 else 0
                            val accSet = accIdx.toHashSet()
                            val items = ArrayList<String>()
                            for (i in ourIdx downTo from) if (i in accSet) items.add(txts[i])   // ปุ่มเราก่อน (ลำดับเดียวกับทางหลัก ให้ hashCode ต่อเนื่อง)
                            for (i in from..ourIdx) if (i !in accSet) items.add(txts[i])       // แล้วข้อความการ์ด
                            val tb = TextBag(); items.forEach { tb.add(it) }
                            if (tb.items.any { PriceParser.hasStrongPrice(it) }) {
                                flatItems = tb.items
                                flatTxt = tb.text()
                                flatNode = listParent
                            }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }
        val outTight = tightTxt.ifEmpty { flatTxt }
        val outText = if (tightTxt.isNotEmpty()) bag.text() else outTight.ifEmpty { bag.text() }
        return CardBox(flatNode ?: card, tightItems ?: flatItems ?: bag.items, outText, outTight, tightNode, tightLevel)
    }

    /** resolve index path จากโหนดเริ่ม → โหนดเป้าหมาย (ตามลำดับ child index) */
    private fun resolvePath(start: AccessibilityNodeInfo, path: List<Int>): AccessibilityNodeInfo? {
        var cur = start
        for (i in path) {
            cur = cur.getChild(i) ?: return null
        }
        return cur
    }

    /** index path จาก root ลงถึงโหนด (ใช้จำตำแหน่งปุ่ม — native search มองไม่เห็นปุ่มบนต้นไม้ลึก 26 ชั้น) */
    private fun pathFromRoot(root: AccessibilityNodeInfo, target: AccessibilityNodeInfo): List<Int>? {
        val chain = ArrayList<AccessibilityNodeInfo>()
        var cur: AccessibilityNodeInfo? = target
        while (cur != null) { chain.add(cur); cur = cur.parent }
        if (chain.isEmpty() || chain.last() != root) return null
        val path = ArrayList<Int>()
        for (i in chain.size - 1 downTo 1) {
            val p = chain[i]
            val c = chain[i - 1]
            var idx = -1
            for (k in 0 until p.childCount) { if (p.getChild(k) == c) { idx = k; break } }
            if (idx < 0) return null
            path.add(idx)
        }
        return path
    }

    /** หา index path ของโหนดแรกที่ text ผ่านเงื่อนไข (DFS ตัน depth 8 / ลูก 10) */
    private fun findPathTo(node: AccessibilityNodeInfo, pred: (String) -> Boolean, depth: Int, path: MutableList<Int>): List<Int>? {
        if (depth > 8) return null
        for (i in 0 until min(node.childCount, 10)) {
            val c = node.getChild(i) ?: continue
            val t = (c.text ?: c.contentDescription)?.toString() ?: ""
            if (t.isNotBlank() && pred(t)) { path.add(i); return path }
            path.add(i)
            val r = findPathTo(c, pred, depth + 1, path)
            if (r != null) return r
            path.removeAt(path.lastIndex)
        }
        return null
    }

    /** ຈຳຕຳແໜ່ງກາດຫຼັງກົດສຳເລັດ — ອໍເດີຖັດໄປອ່ານກົງຈຸດ (ຈ່າຍ IPC ຕອນນີ້ ເພື່ອປະຢັດຕອນອໍເດີຖັດໄປ) */
    private fun rememberCard(btn: AccessibilityNodeInfo, box: CardBox) {
        try {
            val tn = box.tightNode ?: return
            if (box.tightLevel < 0) return
            val pricePath = findPathTo(tn, { PriceParser.hasStrongPrice(it) }, 0, mutableListOf()) ?: return
            val distPath = findPathTo(tn, { PriceParser.hasDistanceLabel(it) }, 0, mutableListOf())
                ?: findPathTo(tn, { PriceParser.distanceKm(it) != null || PriceParser.pickupKm(it) != null }, 0, mutableListOf())
            val r = Rect(); btn.getBoundsInScreen(r)
            if (r.width() <= 0 || r.height() <= 0) return
            cardMem = CardMemory(box.tightLevel, pricePath, distPath, r.width(), r.height(), System.currentTimeMillis())
        } catch (_: Throwable) { cardMem = null }
    }

    /** ອ່ານກາດຕາມຕຳແໜ່ງທີ່ຈຳໄວ້: ຄືນ (priceText, distText) ຫຼື null ຖ້າກາດປ່ຽນ (ລ້າງ cache ທັນທີ) */
    private fun memRead(btn: AccessibilityNodeInfo, mem: CardMemory): Pair<String, String?>? {
        try {
            // btn-only memory (จาก walkFindThrottled — จำแค่ตำแหน่งปุ่ม) → memRead ใช้ไม่ได้ แต่ห้ามล้าง cache
            if (mem.tightLevel < 0 || mem.pricePath.isEmpty()) return null
            // หลายการ์ดซ้อน: path เก่าชี้ตำแหน่งที่เลื่อนไปแล้ว เสี่ยงอ่านราคาการ์ดข้างเคียงมาตัดสินการ์ดเรา (กดผีด้วยราคาผิด) → ล้างแล้ววัดใหม่ทุกรอบ
            if (lastBtnCount > 1) { cardMem = null; return null }
            val r = Rect(); btn.getBoundsInScreen(r)
            // ຂະໜາດປຸ່ມຕ້ອງຄືນເດີມ (ຕຳແໜ່ງ Y ປ່ຽນໄດ້ຕາມກາດທີ່ຊ້ອນກັນ — ບໍ່ກວດຕຳແໜ່ງ)
            if (r.width() <= 0 || r.height() <= 0) return null
            if (mem.btnW > 0 && (Math.abs(r.width() - mem.btnW) > mem.btnW / 3 || Math.abs(r.height() - mem.btnH) > mem.btnH / 3)) {
                cardMem = null; return null
            }
            var tight = btn
            repeat(mem.tightLevel) { tight = tight.parent ?: run { cardMem = null; return null } }
            val pn = resolvePath(tight, mem.pricePath) ?: run { cardMem = null; return null }
            // ກັນກົດມັ່ນ: ໂນດລາຄາຕ້ອງຢູ່ "ເໜືອປຸ່ມ ໃນໄລຍະໜ້າຈໍກາດດຽວກັນ" — ຫຼັງລູກຄ້າຍົກເລີກ ກາດດຈັດໃໝ່ path ເກົ່າອາດໄປຕົກກາດຂ້າງຄຽງ (ອ່ານລາຄາກາດອື່ນມາຕັດສິນ = ກົດມັ່ນ)
            val pr = Rect(); pn.getBoundsInScreen(pr)
            if (pr.bottom > r.top + 50 || r.top - pr.top > 1500) { cardMem = null; return null }
            val priceText = (pn.text ?: pn.contentDescription)?.toString() ?: run { cardMem = null; return null }
            if (!PriceParser.hasStrongPrice(priceText)) { cardMem = null; return null }
            val distText = mem.distPath?.let { p -> resolvePath(tight, p)?.let { n2 -> (n2.text ?: n2.contentDescription)?.toString() } }
            return Pair(priceText, distText)
        } catch (_: Throwable) { cardMem = null; return null }
    }

    /** หน้าต่างเฝ้า 200ms แรกของชุด event: โปรบเบา (1 native search) ทุก 15ms กันกรณี event ถัดไปมาช้า/ถูกรวม
     *  เจอปุ่ม → สแกนเต็มทันที; หมดหน้าต่าง → สแกนปิดท้าย 1 ครั้ง */
    private fun scheduleWatch() {
        if (watchQueued) return
        if (System.currentTimeMillis() - burstStartAt >= WATCH_WINDOW_MS) return
        watchQueued = true
        handler.postDelayed({
            watchQueued = false
            if (System.currentTimeMillis() - burstStartAt >= WATCH_WINDOW_MS) { runScanNow(); return@postDelayed }
            val root = rootInActiveWindow
            if (root == null) { scheduleWatch(); return@postDelayed }
            if (probePrimary(root)) { turboClick(System.currentTimeMillis()); runScanNow() } else scheduleWatch()
        }, WATCH_STEP_MS)
    }

    private fun probePrimary(root: AccessibilityNodeInfo): Boolean {
        for (kw in listOf(PROBE_PRIMARY)) {
            val found = try { root.findAccessibilityNodeInfosByText(kw) } catch (_: Throwable) { null } ?: continue
            if (found.any { n ->
                    val l = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
                    l.isNotEmpty() && l.length <= 24 && l.equals(kw, true)
                }) return true
        }
        return false
    }

    private fun findAcceptButtons(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val candidates = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        walk(root, 0) { n ->
            val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@walk
            if (label.isEmpty() || label.length > 24) return@walk
            var score = 0
            for (kw in Cfg.acceptKeywords) {
                if (label.equals(kw, true)) { score = 100; break }
            }
            if (score == 0) return@walk
            if (!n.isClickable && !hasClickableAncestor(n)) return@walk
            candidates.add(n to score)
        }
        if (candidates.isEmpty() && Cfg.genericCta) {
            val scr = Rect(); root.getBoundsInScreen(scr)
            var best: AccessibilityNodeInfo? = null
            var bestScore = -1
            walk(root, 0) { n ->
                if (!n.isClickable) return@walk
                val lbl = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
                if (lbl.isEmpty() || lbl.length > 20) return@walk
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.width() < scr.width() / 4 || r.height() < 40) return@walk
                val sc = (r.centerY() - scr.top) + (r.centerX() - scr.left) / 2
                if (sc > bestScore) { bestScore = sc; best = n }
            }
            val b = best
            if (b != null) {
                LogStore.add("CTA fallback: " + ((b.text ?: b.contentDescription)?.toString() ?: ""))
                return listOf(b)
            }
        }
        if (candidates.isEmpty()) return emptyList()
        // คืน "ทุกปุ่ม" (normalize ผ่าน buttonRoot + ตัดซ้ำตาม bounds) เรียงตามลำดับในลิสต์ —
        // การ์ดผีที่โดนบัญชีดำจะโดนข้ามที่ประตู การ์ดใหม่ข้างล่างได้คิวในรอบเดียวกัน
        val dedup = HashSet<String>()
        val out = ArrayList<AccessibilityNodeInfo>()
        for (c in candidates.sortedWith(compareByDescending<Pair<AccessibilityNodeInfo, Int>> { it.second }
                .thenBy { area(it.first) })) {
            val br = buttonRoot(c.first)
            val r = Rect(); br.getBoundsInScreen(r)
            if (r.isEmpty) continue
            if (dedup.add("${r.left},${r.top},${r.right},${r.bottom}")) out.add(br)
        }
        return out
    }

    private fun walk(node: AccessibilityNodeInfo?, depth: Int, visit: (AccessibilityNodeInfo) -> Unit) {
        if (node == null || depth > 30) return
        visit(node)
        for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1, visit)
    }

    private fun hasClickableAncestor(n: AccessibilityNodeInfo): Boolean {
        var p = n.parent
        var d = 0
        while (p != null && d < 4) {
            if (p.isClickable) return true
            p = p.parent; d++
        }
        return false
    }

    /** ຕົວຫໍ່ປຸ່ມຈິງ (ViewGroup cd ຍອມຮັບ ຫໍ່ TextView ລູກ) — ຈຸດເລີ່ມນັບ baseAccept/ປີນກາດ ຕ້ອງເປັນຕົວນີ້
     *  (ເລີ່ມທີ່ TextView ລູກ ແລ້ວຖືວ່າ cd ຂອງພໍ່ເປັນປຸ່ມກາດຂ້າງຄຽງ = ຖອຍທັນທີ ບໍ່ເຫັນລາຄາ ບໍ່ກົດເລີຍ) */
    private fun buttonRoot(btn: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var cur = btn
        val b0 = Rect(); btn.getBoundsInScreen(b0)
        var d = 0
        while (d < 4) {
            val p = cur.parent ?: break
            val l = (p.text ?: p.contentDescription)?.toString()?.trim() ?: ""
            if (l.isEmpty() || l.length > 24 || PROBE_KEYWORDS.none { l.equals(it, true) }) break
            val pr0 = Rect(); p.getBoundsInScreen(pr0)
            if (b0.width() > 0 && b0.height() > 0 && !pr0.contains(b0)) break
            cur = p; d++
        }
        return cur
    }

    private fun area(n: AccessibilityNodeInfo): Int {
        val r = Rect(); n.getBoundsInScreen(r)
        return max(1, r.width() * r.height())
    }
    private fun clickNode(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent; depth++
        }
        val r = Rect(); n.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) {
            n.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val jitter = Cfg.clickJitterMs.coerceIn(0, 400)
        val cx = r.exactCenterX() + (Math.random() * jitter - jitter / 2f).toFloat()
        val cy = r.exactCenterY() + (Math.random() * jitter - jitter / 2f).toFloat()
        val path = Path().apply { moveTo(cx, cy) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 45))
            .build()
        return dispatchGesture(g, null, null)
    }

    /** ลูกค้ายกเลิก (ຍົກເລີກ/ยกเลิก บนจอ): รีเซ็ตสถานะทันที — ล้างการ์ดที่จำไว้ + ตัวจับเวลา
     *  เพื่อให้กดออเดอร์ใหม่ได้ทันทีที่การ์ดโผล่ (โดยไม่กดปุ่มใดๆ เอง กันพลาดยืนยัน
     *  "ยกเลิกการเดินทาง" ของคนขับ) */
    private fun detectCustomerCancel(root: AccessibilityNodeInfo?) {
        if (root == null) return
        var found = false
        for (kw in cancelProbes) {
            val hits = try { root.findAccessibilityNodeInfosByText(kw) } catch (_: Throwable) { null } ?: continue
            for (n in hits) {
                val l = ((n.text ?: n.contentDescription)?.toString() ?: "").trim()
                if (l.isNotEmpty() && l.length < 60 && cancelWords.any { l.contains(it, true) }) { found = true; break }
            }
            if (found) break
        }
        if (found && !cancelActive) {
            cancelActive = true
            seen.clear()
            declined.clear()
            cardMem = null   // ການດຈັດໃໝ່ຫຼັງຍົກເລີກ — ລ້າງຄວາມຈຳຕຳແໜ່ງລາຄາ ກັນອ່ານກາດຂ້າງຄຽງມາຕັດສິນ (ກົດມັ່ນ) — ອໍເດີໃໝ່ວັດຄັ້ງທຳອິດຊ້າຂຶ້ນສະເພາະປະມານ 10-30ms ແຕ່ຊັດເຈນ
            pendingConfirmUntil = 0L
            confirmDone = true
            ctaSpecTappedAt = 0L
            ctaFiredAt = 0L
            lastXTryAt = 0L
            lastBackAt = 0L
            LogStore.add("CANCEL detected — รีเซ็ตสถานะ พร้อมกดออเดอร์ใหม่ทันที")
        } else if (!found) {
            cancelActive = false
        }
    }

    /** ถ้าค้างอยู่ที่ชีตรายละเอียดที่ไม่มีปุ่มรับงาน ให้กด back กลับลิสต์
     *  ทำงานเฉพาะช่วง 2 นาทีหลังกดรับ (บริบทหลังคลิก) กันยิง BACK ในจออื่นจนออกจากแอป */
    private fun recoverIfStuck(root: AccessibilityNodeInfo?) {
        val now = System.currentTimeMillis()
        if (now < pendingConfirmUntil) return
        if (now - lastBackAt < 5000L) return
        if (now - lastClickAt > 120_000L) return
        if (now - lastClickAt < 3_000L) return   // ห้ามยิง BACK ใหม่ๆ หลังเพิ่งกด (เคยยิง 67ms หลัง CTA click)
        var hasAccept = false
        var hasCta = false
        walk(root, 0) { n ->
            val l = ((n.text ?: n.contentDescription)?.toString() ?: "").trim()
            if (l.isNotEmpty() && Cfg.acceptKeywords.any { l.equals(it, true) }) hasAccept = true
            if (CTA_LABELS.any { l == it }) hasCta = true
        }
        if (!hasAccept && hasCta) {
            lastBackAt = now
            seen.clear() // กลับมาหน้าลิสต์ใหม่ — ให้พิจารณาการ์ดทั้งหมดใหม่
            declined.clear()
            performGlobalAction(GLOBAL_ACTION_BACK)
            LogStore.add("BACK: sheet without accept button -> returned to list (seen cleared)")
        }
    }

    /** popup ຄ້າງຫຼັງກົດ Request (ລູກຄ້າແຊກ) — ຄົບ popupStuckMs ແລ້ວກົດ X ປິດເພື່ອກັບໄປລໍອໍເດີໃໝ່ */
    private fun closeStuckPopup(root: AccessibilityNodeInfo?, now: Long) {
        if (root == null || ctaFiredAt <= 0L) return
        val dt = now - ctaFiredAt
        if (dt < Cfg.popupStuckMs || dt > Cfg.popupStuckMs + 45_000L) return
        if (now - lastXTryAt < 400L) return
        var clickables = 0
        var ctaBtn: AccessibilityNodeInfo? = null
        var xBtn: AccessibilityNodeInfo? = null
        val ctaLbl = Regex("(?i)^(\\d+\\s*,\\s*)?request(ed)?$")
        walk(root, 0) { n ->
            if (!n.isClickable) return@walk
            clickables++
            val lbl = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
            val r = Rect(); n.getBoundsInScreen(r)
            if (ctaLbl.matches(lbl) && r.width() >= 800 && r.height() >= 120) ctaBtn = n
            else if ((lbl.isEmpty() || lbl.all { it in '\uE000'..'\uF8FF' }) && r.width() in 40..140 && r.height() in 40..140 &&
                Math.abs(r.width() - r.height()) <= 40 && r.right >= 900 && r.top in 200..1600) xBtn = n
        }
        // backoff: ไม่เจอ popup หรือกด X ไปแล้ว = ถอย 5 วิ (popup ปิดจริงรอบถัดไปเจอไม่เจอ popup / แตะพลาดก็ได้ลองใหม่ ไม่ตายทั้งหน้าต่าง — กัน walk เต็มจอทุก 400ms กิน main thread ช่วงล่าออเดอร์) / popup อยู่แต่ยังไม่มี X คง 400ms
        lastXTryAt = now
        if (ctaBtn == null || clickables > 3) { lastXTryAt = now + 5_000L; return }   // ไม่ใช่ popup ນີ້ (ໜ້າລິສດມີ clickable ເຍອະ + ກັນແຕະໄອຄອນ header)
        if (xBtn != null) {
            val r = Rect(); xBtn!!.getBoundsInScreen(r)
            val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 12))
                .build()
            if (dispatchGesture(g, null, null)) {
                lastXTryAt = now + 5_000L
                if (lastClickSig.isNotEmpty()) {
                    seen[lastClickSig] = now   // ກັນຣີຄລິກກາດທີ່ເພິ່ງປິດ popup ອີກ 1 dedupMs
                    declined[lastClickSig] = now + DECLINED_TTL_MS   // ບັນຊີດຳກາດຜີ: ຫ້າມຂໍອີກ 90 ວິ ກັນວນລູປ popup ບັງອໍເດີໃໝ່
                }
                cardMem = null
                LogStore.add("POPUP X → ປິດ popup ຄ້າງ (CTA+${dt}ms)")
            } else gateLog("popupx", "X gesture fail (CTA+${dt}ms)")
        } else {
            gateLog("popupwait", "popup Requested ຍັງ countdown ລໍ X (CTA+${dt}ms)")
        }
    }

    /** กด CTA ยืนยันของชีต (ເອີ້ນລົດ) ทันทีหลังรับออเดอร์ — เปิดใช้ตลอด ไม่มีการหน่วง */
    private fun tryCtaConfirm(root: AccessibilityNodeInfo?) {
        if (confirmDone) return
        if (ctaFiredAt > 0L) return   // ກົດ ເອີ້ນລົດ ໄປແລ້ວຄັ້ງດຽວຕໍ່ອໍເດີ — ບໍ່ກົດຊ້ຳ
        val now = System.currentTimeMillis()
        if (now < confirmAt) return
        if (now > confirmAt + 8000L) { confirmDone = true; return }
        var target: AccessibilityNodeInfo? = null
        walk(root, 0) { n ->
            if (target != null) return@walk
            val l = ((n.text ?: n.contentDescription)?.toString() ?: "").trim()
            if (CTA_LABELS.any { l.equals(it, true) } && (n.isClickable || hasClickableAncestor(n))) target = n
        }
        val t = target ?: return
        val cr = Rect(); t.getBoundsInScreen(cr)
        if (cr.width() > 40 && cr.height() > 30) { ctaRect = cr; ctaRectAt = System.currentTimeMillis() }
        val dt = now - confirmAt
        if (clickNode(t)) {
            confirmDone = true
            ctaFiredAt = System.currentTimeMillis()
            ctaSpecDelayMs = (ctaFiredAt - lastClickAt - 25L).coerceIn(90L, 350L)   // เรียนจังหวะ
            pendingConfirmUntil = 0L
            LogStore.add("CONFIRM CLICKED [${(t.text ?: t.contentDescription ?: "?")}] +${dt}ms")
        }
    }

    private fun tryConfirmDialog(root: AccessibilityNodeInfo) {
        if (System.currentTimeMillis() > pendingConfirmUntil) return
        val strong = mutableListOf("Confirm", "OK")
        strong.addAll(CTA_LABELS)
        var target: AccessibilityNodeInfo? = null
        walk(root, 0) { n ->
            if (target != null) return@walk
            val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@walk
            if (label.length > 20) return@walk
            if (strong.any { label.equals(it, true) } && (n.isClickable || hasClickableAncestor(n))) target = n
        }
        val t = target ?: return
        if (Cfg.dryRun) {
            LogStore.add("DRY-RUN would confirm dialog [${t.text}]")
            return
        }
        if (clickNode(t)) {
            pendingConfirmUntil = 0L
            LogStore.add("CONFIRM dialog clicked [${t.text}]")
        }
    }

    private fun signature(card: AccessibilityNodeInfo, price: Long, text: String): String {
        val oid = PriceParser.orderId(text)
        if (oid != null) return "oid:$oid"
        val r = Rect(); card.getBoundsInScreen(r)
        return "p${price}_${r.top}_${r.left}_${text.hashCode()}"
    }

    fun cardText(card: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        walk(card, 0) { n ->
            val t = n.text?.toString()
            val d = n.contentDescription?.toString()
            if (sb.length < 400) {
                if (!t.isNullOrBlank()) sb.append(t).append('|')
                if (!d.isNullOrBlank()) sb.append(d).append('|')
            }
        }
        return sb.toString()
    }

    /** dump UI tree ปัจจุบันไว้ calibrate keyword/ราคา */
    fun dumpTree(): String {
        val root = rootInActiveWindow ?: return "(no active window)"
        val sb = StringBuilder()
        dumpNode(root, 0, sb)
        if (sb.length == 0) sb.append("(empty tree)")
        return sb.toString()
    }

    private fun dumpNode(n: AccessibilityNodeInfo?, d: Int, sb: StringBuilder) {
        if (n == null || d > 40 || sb.length > 120_000) return
        val t = n.text?.toString()
        val cd = n.contentDescription?.toString()
        if (!t.isNullOrBlank() || !cd.isNullOrBlank() || n.isClickable) {
            val r = Rect(); n.getBoundsInScreen(r)
            sb.append(d).append('|')
                .append(n.className?.toString()?.substringAfterLast('.') ?: "?")
                .append('|').append(oneLine(t)).append('|').append(oneLine(cd))
                .append('|').append(if (n.isClickable) "C" else "-")
                .append('|').append(r.left).append(',').append(r.top).append(',')
                .append(r.right).append(',').append(r.bottom).append(chr10())
        }
        for (i in 0 until n.childCount) dumpNode(n.getChild(i), d + 1, sb)
    }

    private fun oneLine(v: String?): String = if (v == null) "" else v.replace(chr10(), ' ').replace('|', '/')

    private fun chr10(): Char = 10.toChar()

    private fun purgeSeen() {
        val now = System.currentTimeMillis()
        val ttl = Cfg.dedupMs.coerceIn(5_000L, 600_000L)
        synchronized(seen) {
            val it = seen.entries.iterator()
            while (it.hasNext()) if (now - it.next().value > ttl) it.remove()
        }
        synchronized(declined) {
            val it = declined.entries.iterator()
            while (it.hasNext()) if (now >= it.next().value) it.remove()
        }
    }

    private fun rateOk(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(clickTimes) {
            clickTimes.removeAll { now - it > 60_000L }
            if (clickTimes.size >= Cfg.maxPerMinute) return false
            if (clickTimes.isNotEmpty() && now - clickTimes.last() < Cfg.cooldownMs) return false
            clickTimes.add(now)
            return true
        }
    }

    private fun fmt(v: Long): String = String.format("%,d", v)

    fun forceScan() {
        // สแกนใหม่แบบบังคับ = ล้างการ์ดที่จำไว้ ให้พิจารณาซ้ำได้ทั้งหมด (ใช้จากปุ่มในแอป / /scan)
        seen.clear()
        declined.clear()
        cardMem = null
        handler.post(scanTask)
    }
}
