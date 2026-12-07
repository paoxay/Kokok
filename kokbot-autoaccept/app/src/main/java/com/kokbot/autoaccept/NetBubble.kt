package com.kokbot.autoaccept

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.net.InetSocketAddress
import java.net.Socket

/**
 * ปุ่มลอยเช็คสุขภาพเน็ต (NetBubble) — ทับแอป KOKOK · default ปิด (Cfg.netBubble=false) ต้อง opt-in เอง
 *
 * - วาดเป็น TYPE_ACCESSIBILITY_OVERLAY ผ่าน context ของ AutoAcceptService (ไม่ต้องขอ SYSTEM_ALERT_WINDOW)
 * - แยกจาก logic การแข่งของ service โดยสิ้นเชิง: ไม่แตะสถานะการกด/จำการ์ด/ค้อนค้นหาใดๆ ของ service (แตะเฉพาะค่า Cfg.netBubble, Cfg.save และ LogStore)
 * - วัดใน thread ของตัวเอง · view ทั้งหมดสร้างด้วยโค้ด (platform view ล้วน ไม่มี XML layout)
 * - state ทุกตัวแก้บน main thread เท่านั้น (show/hide จาก thread อื่นจะถูก post เข้า main ก่อนเสมอ)
 */
object NetBubble {
    /** เซิร์ฟเวอร์ KOKOK AWS SG — วัด TCP:443 ทีละ IP */
    private val TARGETS = listOf("18.138.201.100", "52.77.155.23", "13.251.19.205")
    private const val CONNECT_TIMEOUT_MS = 3000
    /** ขยับน้อยกว่านี้ (pixel) = แตะ ไม่ใช่ลาก */
    private const val TAP_SLOP_PX = 10f
    /** ตำแหน่งเริ่มต้น (dp) — ซ้ายบน: พ้น header, พ้นปุ่ม X ของ popup (ขวา y~1321), พ้นปุ่มรับ (จบ y~969 บนจอ 1080x2400@450) */
    private const val START_X_DP = 16
    private const val START_Y_DP = 390
    private const val BUBBLE_DP = 48
    private const val PANEL_WIDTH_DP = 280

    private const val GREEN = 0xFF2BE08B.toInt()
    private const val YELLOW = 0xFFFFB020.toInt()
    private const val RED = 0xFFFF6B6B.toInt()

    private val main = Handler(Looper.getMainLooper())

    // ---- state ทั้งหมดด้านล่าง: แก้ได้บน main thread เท่านั้น ----
    /** context ของ service เท่านั้น — TYPE_ACCESSIBILITY_OVERLAY ต้องใช้ window token ของ AccessibilityService */
    private var svc: AutoAcceptService? = null
    private var wm: WindowManager? = null
    private var shown = false
    private var density = 1f
    private var sizePx = 0
    /** ตำแหน่งล่าสุดของ bubble (pixel) — เก็บใน memory อย่างเดียว ไม่ persist ลง prefs */
    private var lastX = -1
    private var lastY = -1
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: PanelView? = null
    private var probing = false
    /** เลขกลุ่มการวัด — ผลของรอบเก่าที่ post กลับมาช้าจะถูกทิ้ง */
    private var probeSeq = 0
    private var downX = 0
    private var downY = 0
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragged = false
    private var moveFailLogged = false

    /** แสดงปุ่มลอย — idempotent (เรียกซ้ำไม่พัง) · svc ต้องเป็น AutoAcceptService เอง */
    fun show(svc: AutoAcceptService) {
        if (Looper.myLooper() == Looper.getMainLooper()) attach(svc) else main.post { attach(svc) }
    }

    /** ซ่อนปุ่มลอย + panel — idempotent (เรียกซ้ำ / ตอนยังไม่เคย show ไม่พัง) */
    fun hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) detach() else main.post { detach() }
    }

    private fun attach(s: AutoAcceptService) {
        if (shown && svc === s) return   // idempotent
        detach()                         // service instance ใหม่ = ถอดหน้าต่างของ token เก่าทิ้งก่อน
        try {
            val w = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            density = s.resources.displayMetrics.density
            sizePx = dp(BUBBLE_DP)
            if (lastX < 0 || lastY < 0) {
                lastX = dp(START_X_DP)
                lastY = dp(START_Y_DP)
            }
            val b = TextView(s)
            b.text = "🌐"
            b.textSize = 22f
            b.setTextColor(Color.WHITE)
            b.gravity = Gravity.CENTER
            b.includeFontPadding = false
            b.background = circle(Color.argb(153, 90, 100, 115))   // เทาโปร่ง 60%
            // ซ่อนจาก accessibility tree — กัน service ตัวเองเดินต้นไม้เข้ามาเจอข้อความ/ปุ่มของ overlay
            b.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            b.setOnTouchListener(bubbleTouch)
            val p = overlayParams(sizePx, sizePx, 0)
            p.x = lastX
            p.y = lastY
            w.addView(b, p)
            svc = s
            wm = w
            bubble = b
            bubbleParams = p
            shown = true
            LogStore.add("NETBUBBLE shown")
        } catch (t: Throwable) {
            LogStore.add("NETBUBBLE show failed: ${t.javaClass.simpleName} ${t.message}")
            svc = null
            wm = null
            bubble = null
            bubbleParams = null
            shown = false
        }
    }

    private fun detach() {
        probeSeq++        // ทิ้งผลวัดที่กำลังเดินอยู่ (กันเปิด panel หลังปิดปุ่มลอยแล้ว)
        probing = false
        hidePanel()
        val b = bubble
        val w = wm
        bubble = null
        bubbleParams = null
        svc = null
        wm = null
        if (shown && b != null && w != null) {
            try {
                w.removeViewImmediate(b)
                LogStore.add("NETBUBBLE hidden")
            } catch (t: Throwable) {
                LogStore.add("NETBUBBLE remove failed: ${t.javaClass.simpleName} ${t.message}")
            }
        }
        shown = false
    }

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    /**
     * พารามิเตอร์หน้าต่าง overlay — FLAG_NOT_FOCUSABLE (ไม่ขโมย focus/key event จากแอป)
     * + FLAG_NOT_TOUCH_MODAL (ไม่กิน touch นอกขอบตัวเอง — แตะ/ทางของบอทที่อยู่นอกหน้าต่างลอดผ่านได้ตามปกติ)
     */
    private fun overlayParams(w: Int, h: Int, extraFlags: Int): WindowManager.LayoutParams {
        val p = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or extraFlags,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        return p
    }

    private fun circle(fill: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setStroke(dp(1), Color.argb(220, 255, 255, 255))
    }

    private fun roundRect(fill: Int, radiusDp: Int, strokeDp: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(strokeDp), strokeColor)
        }

    // ---- ลากย้าย + แตะวัด ----

    private val bubbleTouch = View.OnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = lastX
                downY = lastY
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragged = false
                moveFailLogged = false
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!dragged && dx * dx + dy * dy >= TAP_SLOP_PX * TAP_SLOP_PX) dragged = true
                if (dragged) moveBubble(downX + dx.toInt(), downY + dy.toInt())
                true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) startProbe()   // แตะ (ขยับ < 10px) = วัด
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragged = false
                true
            }
            else -> false
        }
    }

    private fun moveBubble(nx: Int, ny: Int) {
        val b = bubble ?: return
        val p = bubbleParams ?: return
        val w = wm ?: return
        val dm = svc?.resources?.displayMetrics ?: return
        lastX = nx.coerceIn(0, (dm.widthPixels - sizePx).coerceAtLeast(0))
        lastY = ny.coerceIn(0, (dm.heightPixels - sizePx).coerceAtLeast(0))
        p.x = lastX
        p.y = lastY
        try {
            w.updateViewLayout(b, p)
        } catch (t: Throwable) {
            if (!moveFailLogged) {   // log ครั้งเดียวต่อการลาก กัน spam
                moveFailLogged = true
                LogStore.add("NETBUBBLE move failed: ${t.javaClass.simpleName} ${t.message}")
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        val b = bubble ?: return
        try {
            b.text = if (busy) "…" else "🌐"
            b.background = circle(if (busy) Color.argb(204, 255, 152, 0) else Color.argb(153, 90, 100, 115))
        } catch (t: Throwable) {
            LogStore.add("NETBUBBLE busy state failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /** วัดใหม่: ซ่อน panel → bubble ส้ม "…" ระหว่างวัด → เสร็จแล้วเปิด panel ผล */
    private fun startProbe() {
        if (!shown || probing) return
        try {
            probing = true
            val seq = ++probeSeq
            hidePanel()
            setBusy(true)
            Thread {
                val res = probe()
                main.post {
                    if (seq != probeSeq) return@post
                    probing = false
                    try {
                        setBusy(false)
                        if (shown) showPanel(res)
                    } catch (t: Throwable) {
                        LogStore.add("NETBUBBLE render failed: ${t.javaClass.simpleName} ${t.message}")
                    }
                }
            }.apply { isDaemon = true; name = "kokbot-netbubble" }.start()
        } catch (t: Throwable) {
            probing = false
            setBusy(false)
            LogStore.add("NETBUBBLE probe start failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /** ปิดเองได้สมบูรณ์: ซ่อนปุ่มลอย + ปิดค่า config + บันทึก */
    private fun closeByUser() {
        try {
            Cfg.netBubble = false
            svc?.let { Cfg.save(it) }
            LogStore.add("NETBUBBLE hidden by user")
        } catch (t: Throwable) {
            LogStore.add("NETBUBBLE close failed: ${t.javaClass.simpleName} ${t.message}")
        }
        hide()
    }

    // ---- ผลวัด → panel ----

    /** panel ผลวัด — แตะนอกหน้าต่าง (ACTION_OUTSIDE) = ซ่อน panel, bubble ยังอยู่ */
    private class PanelView(ctx: Context) : LinearLayout(ctx) {
        var onOutside: (() -> Unit)? = null

        init { orientation = LinearLayout.VERTICAL }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                onOutside?.invoke()
                return true
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private fun hidePanel() {
        val p = panel ?: return
        val w = wm
        panel = null
        if (w != null) {
            try {
                w.removeViewImmediate(p)
            } catch (t: Throwable) {
                LogStore.add("NETBUBBLE panel remove failed: ${t.javaClass.simpleName} ${t.message}")
            }
        }
    }

    private fun showPanel(res: List<Pair<String, Long?>>) {
        val s = svc ?: return
        val w = wm ?: return
        hidePanel()
        try {
            val width = dp(PANEL_WIDTH_DP)
            val root = PanelView(s)
            root.background = roundRect(Color.argb(217, 0, 0, 0), 16, 1, Color.argb(90, 255, 255, 255))   // ดำโปร่ง 85%
            root.setPadding(dp(16), dp(14), dp(16), dp(14))
            root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            root.onOutside = { main.post { hidePanel() } }

            root.addView(wrap(panelText(s, "เช็คสุขภาพเน็ต (KOKOK)", 15f, Color.WHITE, true)))
            for ((ip, ms) in res) {
                val line = "$ip … " + (if (ms == null) "หมดเวลา" else "${ms}ms")
                root.addView(wrap(panelText(s, line, 13f, Color.WHITE, false, true), 4))
            }
            val med = median(res)
            root.addView(wrap(panelText(s, summaryText(med), 13f, summaryColor(med), true), 10))

            val buttons = LinearLayout(s)
            buttons.orientation = LinearLayout.HORIZONTAL
            buttons.addView(panelButton(s, "วัดใหม่") { main.post { startProbe() } })
            val btnClose = panelButton(s, "✕ ปิดปุ่มลอย") { main.post { closeByUser() } }
            (btnClose.layoutParams as LinearLayout.LayoutParams).rightMargin = 0
            buttons.addView(btnClose)
            root.addView(wrap(buttons, 12))

            // วัดก่อนเพื่อรู้ความสูง → วางใต้ bubble ให้อยู่ในจอ (เลยล่างจอ = วางเหนือ bubble แทน)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val ph = root.measuredHeight
            val dm = s.resources.displayMetrics
            val p = overlayParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            )
            p.x = lastX.coerceIn(0, (dm.widthPixels - width).coerceAtLeast(0))
            p.y = lastY + sizePx + dp(8)
            if (ph > 0 && p.y + ph > dm.heightPixels) p.y = (lastY - dp(8) - ph).coerceAtLeast(0)
            w.addView(root, p)
            panel = root
            LogStore.add("NETBUBBLE " + res.joinToString(" ") { (ip, ms) -> "$ip=" + (ms?.let { "${it}ms" } ?: "หมดเวลา") } + " median=" + (med?.toString() ?: "-"))
        } catch (t: Throwable) {
            panel = null
            LogStore.add("NETBUBBLE panel failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    private fun wrap(v: View, topDp: Int = 0): View {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(topDp)
        v.layoutParams = lp
        return v
    }

    private fun panelText(ctx: Context, t: String, sp: Float, color: Int, bold: Boolean, mono: Boolean = false): TextView {
        val v = TextView(ctx)
        v.text = t
        v.textSize = sp
        v.setTextColor(color)
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        if (mono) v.typeface = Typeface.MONOSPACE
        return v
    }

    private fun panelButton(ctx: Context, t: String, onClick: () -> Unit): TextView {
        val v = TextView(ctx)
        v.text = t
        v.gravity = Gravity.CENTER
        v.textSize = 13f
        v.setTextColor(Color.WHITE)
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        v.background = roundRect(Color.argb(60, 255, 255, 255), 12, 1, Color.argb(140, 255, 255, 255))
        v.setPadding(dp(10), dp(10), dp(10), dp(10))
        v.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.rightMargin = dp(8)
        v.layoutParams = lp
        return v
    }

    /** median ของค่าที่วัดสำเร็จ · null = fail ทั้งหมด */
    private fun median(res: List<Pair<String, Long?>>): Long? {
        val ok = res.mapNotNull { it.second }.sorted()
        if (ok.isEmpty()) return null
        val n = ok.size
        return if (n % 2 == 1) ok[n / 2] else (ok[n / 2 - 1] + ok[n / 2]) / 2L
    }

    private fun summaryText(med: Long?): String = when {
        med == null -> "ช้า/กระตุก — ลองสลับ WiFi↔4G หรือย้ายจุดยืน"
        med <= 160L -> "ดีมาก ✅"
        med <= 350L -> "ช้านิด ยังใช้ได้"
        else -> "ช้า/กระตุก — ลองสลับ WiFi↔4G หรือย้ายจุดยืน"
    }

    private fun summaryColor(med: Long?): Int = when {
        med == null -> RED
        med <= 160L -> GREEN
        med <= 350L -> YELLOW
        else -> RED
    }

    // ---- probe: TCP:443 ไปเซิร์ฟเวอร์ KOKOK (background thread เท่านั้น) ----

    /** วัดแต่ละ IP 1 ครั้ง — คืน [ip, ms] · fail = null · ไม่ครั้งเด็ดที่จะ throw */
    internal fun probe(): List<Pair<String, Long?>> {
        val out = ArrayList<Pair<String, Long?>>(TARGETS.size)
        for (ip in TARGETS) {
            out.add(ip to connectMs(ip))
        }
        return out
    }

    private fun connectMs(ip: String): Long? {
        var s: Socket? = null
        return try {
            val sock = Socket()
            s = sock
            val t0 = SystemClock.elapsedRealtime()
            sock.connect(InetSocketAddress(ip, 443), CONNECT_TIMEOUT_MS)
            SystemClock.elapsedRealtime() - t0
        } catch (t: Throwable) {
            null
        } finally {
            try { s?.close() } catch (_: Throwable) {}
        }
    }
}
