package com.kokbot.autoaccept

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    // ── Design tokens ──
    private val BG = Color.parseColor("#070B14")
    private val CARD = Color.parseColor("#101828")
    private val CARD2 = Color.parseColor("#0B1322")
    private val STROKE = Color.parseColor("#1D2A44")
    private val ACCENT = Color.parseColor("#2BE08B")
    private val ACCENT_DIM = Color.parseColor("#153C2C")
    private val TEXT = Color.parseColor("#F1F5F9")
    private val MUTED = Color.parseColor("#8494B8")
    private val WARN = Color.parseColor("#FFB020")
    private val DANGER = Color.parseColor("#FF6B6B")
    private val BLUE = Color.parseColor("#60A5FA")

    private lateinit var root: LinearLayout
    private lateinit var pill: TextView
    private lateinit var logView: TextView
    private lateinit var statView: TextView
    private lateinit var statSub: TextView
    private lateinit var backendState: TextView
    private lateinit var accountInfo: TextView
    private lateinit var tStrike: TextView
    private lateinit var tSeen: TextView
    private lateinit var tFare: TextView
    private lateinit var tKm: TextView

    private lateinit var etFare: EditText
    private lateinit var etMaxKm: EditText
    private lateinit var etUrl: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var swEnabled: Switch
    private lateinit var swTurbo: Switch
    private lateinit var swNetBubble: Switch
    /** กำลังดึง switch NetBubble กลับมาตรง Cfg (ค่าเปลี่ยนจาก panel ปุ่มลอย / /config) — ไม่ให้ listener ยิงกลับ */
    private var syncingNetBubble = false

    /** false = อยู่หน้าล็อกอิน (ยังไม่เห็นเมนูบอท) */
    private var loggedIn = false
    /** กำลังตรวจสิทธิ์อยู่ — ห้ามให้ refreshLive เขียนทับข้อความผลตรวจ */
    @Volatile private var checking = false

    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshLive()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        window.decorView.systemUiVisibility = 0
        Cfg.init(this)
        askNotifPermission()
        // ต้องล็อกอินก่อนถึงเห็นเมนูบอท — มี token ค้างจาก session เดิมก็เข้าได้เลย
        if (Cfg.backendToken.isEmpty()) buildLoginUi() else buildMainUi()
    }

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    // ── helpers ──

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun round(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(radius).toFloat()
        if (stroke > 0) g.setStroke(dp(stroke), strokeColor)
        return g
    }

    private fun scaffold(): ScrollView {
        val sc = ScrollView(this)
        sc.setBackgroundColor(BG)
        sc.isFillViewport = true
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(22) + statusBarHeight(), dp(18), dp(34))
        sc.addView(root)
        setContentView(sc)
        return sc
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = round(CARD, 22, 1, STROKE)
        c.setPadding(dp(18), dp(18), dp(18), dp(18))
        val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        lp.bottomMargin = dp(14)
        c.layoutParams = lp
        return c
    }

    private fun label(t: String, size: Int = 13, color: Int = MUTED, bold: Boolean = false): TextView {
        val v = TextView(this)
        v.text = t
        v.setTextColor(color)
        v.textSize = size.toFloat()
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return v
    }

    private fun field(initial: String, hint: String, numeric: Boolean): EditText {
        val e = EditText(this)
        e.setText(initial)
        e.hint = hint
        e.setTextColor(TEXT)
        e.setHintTextColor(Color.parseColor("#42527A"))
        e.textSize = 18f
        e.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        e.background = round(CARD2, 14, 1, STROKE)
        e.setPadding(dp(14), dp(12), dp(14), dp(12))
        e.inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        else InputType.TYPE_CLASS_TEXT
        val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        lp.topMargin = dp(10)
        e.layoutParams = lp
        return e
    }

    private fun chip(t: String, onTap: () -> Unit): TextView {
        val v = TextView(this)
        v.text = t
        v.setTextColor(TEXT)
        v.textSize = 13f
        v.gravity = Gravity.CENTER
        v.background = round(CARD2, 12, 1, STROKE)
        v.setPadding(dp(14), dp(8), dp(14), dp(8))
        v.setOnClickListener { onTap() }
        val lp = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        lp.rightMargin = dp(8)
        lp.topMargin = dp(10)
        v.layoutParams = lp
        return v
    }

    private fun chipRow(items: List<Pair<String, () -> Unit>>): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (item in items) r.addView(chip(item.first, item.second))
        return r
    }

    private fun button(t: String, filled: Boolean, onTap: () -> Unit): TextView {
        val b = TextView(this)
        b.text = t
        b.gravity = Gravity.CENTER
        b.textSize = 15f
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        b.setTextColor(if (filled) Color.parseColor("#04180F") else TEXT)
        b.background = if (filled) round(ACCENT, 16)
        else round(Color.parseColor("#16213A"), 16, 1, Color.parseColor("#2A3A56"))
        b.setPadding(dp(10), dp(15), dp(10), dp(15))
        b.setOnClickListener { onTap() }
        val lp = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        lp.rightMargin = dp(8)
        b.layoutParams = lp
        return b
    }

    /** ปุ่มเต็มความกว้าง (primary action) */
    private fun buttonWide(t: String, filled: Boolean, onTap: () -> Unit): TextView {
        val b = button(t, filled, onTap)
        val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        lp.topMargin = dp(6)
        b.layoutParams = lp
        return b
    }

    private fun row(vararg v: View): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (x in v) r.addView(x)
        return r
    }

    private fun sectionTitle(t: String): TextView = label(t, 15, TEXT, true)

    /** กล่องสถิติเล็ก (label + value monospace) */
    private fun statTile(caption: String): Pair<LinearLayout, TextView> {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = round(CARD2, 14, 1, STROKE)
        box.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        lp.marginEnd = dp(6)
        lp.bottomMargin = dp(6)
        box.layoutParams = lp
        val v = TextView(this)
        v.setTextColor(TEXT)
        v.textSize = 17f
        v.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        box.addView(label(caption, 11, MUTED))
        box.addView(v)
        return box to v
    }

    private fun logBox(): TextView {
        val v = TextView(this)
        v.setTextColor(Color.parseColor("#9FE8C6"))
        v.textSize = 10f
        v.typeface = Typeface.MONOSPACE
        v.background = round(Color.parseColor("#060C18"), 12, 1, STROKE)
        v.setPadding(dp(12), dp(10), dp(12), dp(10))
        return v
    }

    private fun header(hasPill: Boolean) {
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val tl = LinearLayout(this)
        tl.orientation = LinearLayout.VERTICAL
        tl.addView(label("ຜີນ້ອຍ", 27, TEXT, true))
        tl.addView(label("ຜູ້ຊ່ວຍຄົນຂັບ", 12, MUTED))
        head.addView(tl, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (hasPill) {
            pill = label("● OFF", 13, DANGER, true)
            pill.gravity = Gravity.CENTER
            pill.setPadding(dp(14), dp(7), dp(14), dp(7))
            pill.background = round(Color.parseColor("#2A1620"), 20)
            head.addView(pill)
        }
        root.addView(head)
        val gap = Space(this)
        gap.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(18))
        root.addView(gap)
    }

    private fun footer() {
        val f = label("KOKBOT v1.1 · โหมด Accessibility (ไม่แก้ APK เป้าหมาย)", 11, MUTED)
        f.gravity = Gravity.CENTER
        f.setPadding(0, dp(6), 0, 0)
        root.addView(f)
    }

    // ── หน้าล็อกอิน — ประตูเดียวเข้าสู่เมนูบอท ──

    private fun buildLoginUi() {
        loggedIn = false
        scaffold()

        val brand = LinearLayout(this)
        brand.orientation = LinearLayout.VERTICAL
        brand.gravity = Gravity.CENTER_HORIZONTAL
        brand.setPadding(0, dp(16), 0, dp(6))
        val logo = android.widget.ImageView(this)
        logo.setImageResource(R.mipmap.ic_launcher_fg)
        logo.background = round(Color.parseColor("#1E1E24"), 24, 1, Color.parseColor("#2A2A44"))
        logo.setPadding(dp(8), dp(8), dp(8), dp(8))
        val logoLp = LinearLayout.LayoutParams(dp(104), dp(104))
        logo.layoutParams = logoLp
        brand.addView(logo)
        val nm = label("ຜີນ້ອຍ", 26, TEXT, true)
        nm.gravity = Gravity.CENTER
        nm.setPadding(0, dp(12), 0, 0)
        brand.addView(nm)
        val tg = label("ຜູ້ຊ່ວຍຄົນຂັບ", 12, MUTED)
        tg.gravity = Gravity.CENTER
        brand.addView(tg)
        root.addView(brand)

        val c = card()
        c.addView(sectionTitle("ເຂົ້າສູ່ລະບົບ"))
        c.addView(label("ກະລຸນາເຂົ້າສູ່ລະບົບກ່ອນເລີ່ມໃຊ້ງານ", 12, MUTED))
        c.addView(label("ຊື່ຜູ້ໃຊ້ / ຊື່ບັນຊີ", 12, MUTED))
        etUser = field(Cfg.backendUser, "username", false)
        etUser.textSize = 15f
        c.addView(etUser)
        c.addView(label("รหัสผ่าน", 12, MUTED))
        etPass = field(Cfg.backendPass, "password", false)
        etPass.textSize = 15f
        etPass.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        c.addView(etPass)
        val bstate = label(
            if (Cfg.backendMsg.isEmpty()) "ຍັງບໍ່ໄດ້ເຊື່ອມຕໍ່" else Cfg.backendMsg, 12,
            msgColor(if (Cfg.backendToken.isEmpty()) MUTED else ACCENT))
        backendState = bstate
        bstate.setPadding(0, dp(10), 0, dp(10))
        c.addView(bstate)
        c.addView(buttonWide("ເຂົ້າສູ່ລະບົບ", true) { doLogin() })
        c.addView(buttonWide("ຕັ້ງຄ່າສິດການເຂົ້າເຖິງ", false) { openA11y() })
        root.addView(c)

        val s = card()
        s.addView(sectionTitle("ສະຖານະ"))
        statView = label("", 13, TEXT, true)
        statView.setPadding(0, dp(2), 0, dp(6))
        s.addView(statView)
        root.addView(s)

        footer()
    }

    // ── หน้าเมนูหลัก (หลังล็อกอิน) ──

    private fun buildMainUi() {
        loggedIn = true
        scaffold()
        header(hasPill = true)

        // HERO — สถานะการทำงาน + สถิติสด
        val hero = card()
        statView = label("", 17, ACCENT, true)
        statView.setPadding(0, dp(2), 0, dp(2))
        hero.addView(statView)
        statSub = label("", 11, MUTED)
        hero.addView(statSub)

        val r1 = LinearLayout(this)
        r1.orientation = LinearLayout.HORIZONTAL
        val (b1, v1) = statTile("กดรับงานแล้ว")
        tStrike = v1
        r1.addView(b1)
        val (b2, v2) = statTile("เห็นการ์ด")
        tSeen = v2
        r1.addView(b2)
        hero.addView(r1)

        val r2 = LinearLayout(this)
        r2.orientation = LinearLayout.HORIZONTAL
        val (b3, v3) = statTile("ราคาขั้นต่ำ")
        tFare = v3
        r2.addView(b3)
        val (b4, v4) = statTile("ระยะรับงาน")
        tKm = v4
        r2.addView(b4)
        hero.addView(r2)
        root.addView(hero)

        // เปิด/ปิดบอท
        val m = card()
        m.addView(sectionTitle("เปิดใช้งานบอท"))
        swEnabled = Switch(this)
        swEnabled.text = "รับออเดอร์อัตโนมัติ"
        swEnabled.textSize = 14f
        swEnabled.setTextColor(TEXT)
        swEnabled.thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        swEnabled.trackTintList = android.content.res.ColorStateList.valueOf(ACCENT_DIM)
        swEnabled.setPadding(0, dp(10), 0, dp(6))
        m.addView(swEnabled)
        m.addView(label("สแกนออเดอร์ตลอดเวลา — ต้องล็อกอินและเปิดสิทธิ์เข้าถึง และจอต้องเปิดอยู่", 12, MUTED))
        root.addView(m)

        // ⚡ Turbo — กดทันทีเมื่อมีออเดอร์ (เช็คราคา/ระยะแวบเดียวตามค่าที่ตั้งด้านล่าง)
        val t = card()
        t.addView(sectionTitle("⚡ Turbo — ກົດທັນທີ"))
        swTurbo = Switch(this)
        swTurbo.text = "ເປີດ Turbo (ໄວສຸດ)"
        swTurbo.textSize = 14f
        swTurbo.setTextColor(TEXT)
        swTurbo.thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        swTurbo.trackTintList = android.content.res.ColorStateList.valueOf(ACCENT_DIM)
        swTurbo.setPadding(0, dp(10), 0, dp(6))
        t.addView(swTurbo)
        t.addView(label("ກົດຮັບວຽກທັນທີເມື່ອມີອໍເດີ — ຍັງກວດລາຄາ/ລະຍະຫ່າງຕາມທີ່ຕັ້ງໃນຫົວຂໍ້ ການຮັບວຽກ", 12, MUTED))
        root.addView(t)

        // 🌐 ปุ่มลอยเช็คเน็ต (NetBubble) — ทับแอป KOKOK · default ปิด ต้องเปิดเอง
        val nb = card()
        swNetBubble = Switch(this)
        swNetBubble.text = "🌐 ปุ่มลอยเช็คเน็ต (ทับหน้า KOKOK)"
        swNetBubble.textSize = 14f
        swNetBubble.setTextColor(TEXT)
        swNetBubble.thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        swNetBubble.trackTintList = android.content.res.ColorStateList.valueOf(ACCENT_DIM)
        swNetBubble.setPadding(0, dp(10), 0, dp(6))
        nb.addView(swNetBubble)
        nb.addView(label("แตะปุ่มลอยเพื่อวัดความหน่วงไปเซิร์ฟเวอร์ KOKOK — ลากย้ายได้ ปิดเองได้", 12, MUTED))
        root.addView(nb)

        // เกณฑ์การรับงาน
        val p1 = card()
        p1.addView(sectionTitle("🎯 การรับงาน"))
        p1.addView(label("ราคาที่รับขั้นต่ำ (₭) — ต่ำกว่านี้ข้ามทันที", 12, MUTED))
        etFare = field(Cfg.minFare.toString(), "25000", true)
        p1.addView(etFare)
        p1.addView(chipRow(listOf(
            "20,000" to fun() { etFare.setText("20000") },
            "25,000" to fun() { etFare.setText("25000") },
            "35,000" to fun() { etFare.setText("35000") },
            "50,000" to fun() { etFare.setText("50000") }
        )))
        p1.addView(label("ระยะรับงาน (กม.) — รับเฉพาะที่จุดรับไม่เกินค่านี้ · 0 = ไม่จำกัด", 12, MUTED))
        etMaxKm = field(Cfg.maxDistanceKm.toString(), "0", true)
        p1.addView(etMaxKm)
        p1.addView(chipRow(listOf(
            "ไม่จำกัด" to fun() { etMaxKm.setText("0") },
            "1 กม." to fun() { etMaxKm.setText("1") },
            "3 กม." to fun() { etMaxKm.setText("3") },
            "5 กม." to fun() { etMaxKm.setText("5") },
            "10 กม." to fun() { etMaxKm.setText("10") }
        )))
        root.addView(p1)

        // บัญชี — แบบสะอาด ไม่มีฟอร์มล็อกอินซ้ำในเมนู
        val p5 = card()
        p5.addView(sectionTitle("👤 ບັນຊີ"))
        accountInfo = label("", 13, TEXT)
        accountInfo.setPadding(0, dp(4), 0, dp(8))
        p5.addView(accountInfo)
        p5.addView(row(
            button("ກວດສິດ", true) { doCheck() },
            button("ອອກຈາກລະບົບ", false) { doLogout() }
        ))
        root.addView(p5)

        // ปุ่ม action
        root.addView(buttonWide("💾 บันทึกการตั้งค่า", true) { saveAll() })
        root.addView(row(
            button("เปิดแอปคนขับ", false) { openDriver() },
            button("บันทึก & สแกนใหม่", false) { saveAll(); rescan() }
        ))
        root.addView(buttonWide("สิทธิ์เข้าใช้งาน (Accessibility)", false) { openA11y() })

        swEnabled.isChecked = Cfg.enabled
        swTurbo.isChecked = Cfg.turbo
        swNetBubble.isChecked = Cfg.netBubble   // ตั้งค่าก่อนใส่ listener — กันยิง setNetBubble ตอนสร้างหน้า
        swNetBubble.setOnCheckedChangeListener { _, checked ->
            if (syncingNetBubble) return@setOnCheckedChangeListener
            AutoAcceptService.setNetBubble(checked)
            // service ยังไม่ต่อ = setNetBubble บันทึกไม่ได้ (ไม่มี context) → บันทึกเอง ให้ค่าอยู่รอดจน service ต่อ
            if (AutoAcceptService.instance == null) Cfg.save(this)
        }
    }

    // ── actions ──

    private fun num(e: EditText, def: Long): Long = e.text.toString().filter { it.isDigit() }.toLongOrNull() ?: def

    private fun saveAll() {
        var fare = num(etFare, Cfg.minFare)
        if (fare < 0) fare = 0
        var maxKm = etMaxKm.text.toString().trim().toDoubleOrNull() ?: 0.0
        if (maxKm < 0) maxKm = 0.0

        Cfg.minFare = fare
        Cfg.minKm = 0.0
        Cfg.maxDistanceKm = maxKm
        Cfg.enabled = swEnabled.isChecked
        Cfg.turbo = swTurbo.isChecked
        Cfg.save(this)
        toast("บันทึกแล้ว · ₭" + Cfg.minFare + " · จุดรับ ≤ " + (if (Cfg.maxDistanceKm > 0) Cfg.maxDistanceKm.toString() + " กม." else "ไม่จำกัด"))
        refreshLive()
    }

    private fun doLogin() {
        // URL เซิร์ฟเวอร์ถูกฝังในแอป (ปิดบังไม่โชว์ใน UI) — แก้ได้เฉพาะผ่าน /config ของ CtrlServer
        if (this::etUrl.isInitialized) {
            Cfg.backendUrl = etUrl.text.toString().trim()
        }
        Cfg.backendUser = etUser.text.toString().trim()
        Cfg.backendPass = etPass.text.toString()
        Cfg.save(this)
        backendState.setTextColor(MUTED)
        backendState.text = "กำลังเชื่อมต่อ..."
        Backend.login(this) { ok, msg ->
            ui.post {
                backendState.setTextColor(if (ok) ACCENT else msgColor(WARN))
                backendState.text = msg
                if (ok && !loggedIn) buildMainUi()
            }
        }
    }

    private fun doCheck() {
        val target = if (loggedIn) accountInfo else backendState
        checking = true
        target.setTextColor(MUTED)
        target.text = "ກຳລັງກວດສິດ..."
        Backend.check(this) { ok, msg ->
            ui.post {
                checking = false
                target.setTextColor(if (ok) ACCENT else WARN)
                target.text = msg
            }
        }
    }

    private fun doLogout() {
        Cfg.backendToken = ""
        Cfg.backendMsg = "ออกจากระบบแล้ว"
        Cfg.save(this)
        toast("ออกจากระบบแล้ว — บอทหยุดทำงานจนกว่าจะล็อกอินใหม่")
        buildLoginUi()
    }

    private fun openA11y() {
        try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Throwable) {
            toast("เปิดการตั้งค่าไม่ได้")
        }
    }

    /** ขอสิทธิ์แจ้งเตือน (Android 13+) — ถามครั้งเดียวตอนเปิดแอป ไม่มีหน้าอธิบาย (ใช้โชว์ notification สถานะ LIVE ของบอท; ปฏิเสธ = บอทยังทำงาน แค่ไม่เห็นสถานะ) */
    private fun askNotifPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
    }

    private fun openDriver() {
        val i = packageManager.getLaunchIntentForPackage("com.coconutsilo.kokkokexpress.driver")
        if (i != null) startActivity(i) else toast("ไม่พบแอปคนขับ")
    }

    private fun rescan() {
        try { AutoAcceptService.instance?.forceScan() } catch (e: Throwable) { }
        toast("สแกนใหม่แล้ว")
    }

    private fun toast(t: String) {
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** ข้อความแจ้งบัญชีหมดอายุ/ถูกปิด = สีแดงเตือนชัดเจน นอกนั้นใช้สีที่ส่งมา */
    private fun msgColor(def: Int): Int =
        if (Cfg.backendMsg.contains("หมดอายุ") || Cfg.backendMsg.contains("ปิดการใช้งาน")) DANGER else def

    // ── live refresh ──

    private fun refreshLive() {
        // session ถูกเด้งระหว่างใช้งาน (หมดอายุ/เซิร์ฟเวอร์ปิด) → ดีดกลับหน้าล็อกอิน
        if (loggedIn && Cfg.backendToken.isEmpty()) {
            buildLoginUi()
            return
        }
        val locked = Cfg.backendToken.isEmpty()
        val on = (AutoAcceptService.instance != null) && Cfg.enabled && !locked
        val svcOk = AutoAcceptService.instance != null

        // pill มีเฉพาะหน้าเมนู (หน้าล็อกอินใช้ statView แสดงสถานะแทน)
        if (this::pill.isInitialized) {
            pill.text = when {
                locked -> "● LOCKED"
                on -> "● LIVE"
                else -> "● OFF"
            }
            pill.setTextColor(if (on) ACCENT else if (locked) WARN else DANGER)
            pill.background = round(
                if (on) Color.parseColor("#0F2A20")
                else if (locked) Color.parseColor("#2A2216")
                else Color.parseColor("#2A1620"), 20)
        }

        if (loggedIn) {
            // ค่าถูกเปลี่ยนจากทางอื่น (ปุ่มปิดปุ่มลอยบน panel / /config) → ดึง switch กลับมาตรง Cfg โดยไม่ยิง listener ซ้ำ
            if (swNetBubble.isChecked != Cfg.netBubble) {
                syncingNetBubble = true
                swNetBubble.isChecked = Cfg.netBubble
                syncingNetBubble = false
            }
            if (!checking) {
                accountInfo.text = "ผู้ใช้: " + Cfg.backendUser +
                    " · สิทธิ์: " + (if (Cfg.backendRole.isEmpty()) "-" else Cfg.backendRole) +
                    "\nอายุ: " + (if (Cfg.backendExpiresAt.isEmpty()) "-" else Cfg.backendExpiresAt) +
                    (if (Cfg.backendFeatures.isNotBlank()) "\nฟีเจอร์: " + Cfg.backendFeatures else "")
            }
            statView.text = when {
                locked -> "🔒 ກະລຸນາເຂົ້າສູ່ລະບົບກ່ອນ"
                on -> "ພີນ້ອຍກຳລັງຮັບວຽກໃຫ້"
                else -> "ຢຸດຮັບວຽກ (ປິດສະວິດຢູ່)"
            }
            statView.setTextColor(if (on) ACCENT else if (locked) WARN else DANGER)
            statSub.text = "ບໍລິການ " + (if (svcOk) "ພ້ອມ" else "ບໍ່ພ້ອມ") + " · ພ້ອມຮັບວຽກຕະຫຼອດ"
            tStrike.text = LogStore.clickCount.toString()
            tSeen.text = LogStore.seenCount.toString()
            tFare.text = if (Cfg.minFare > 0) "₭" + String.format("%,d", Cfg.minFare) else "—"
            tKm.text = if (Cfg.maxDistanceKm > 0) Cfg.maxDistanceKm.toString() + " ກມ" else "ไม่จำกัด"
        } else {
            statView.text = "ບໍລິການ " + (if (svcOk) "ພ້ອມແລ້ວ" else "ຍັງບໍ່ພ້ອມ") +
                " — ເປີດສະວິດ ຜີນ້ອຍ ໃນການຕັ້ງຄ່າສິດການເຂົ້າເຖິງ"
            statView.setTextColor(if (svcOk) ACCENT else WARN)
        }
    }
}
