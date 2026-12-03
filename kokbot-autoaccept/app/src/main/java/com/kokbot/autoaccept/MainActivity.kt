package com.kokbot.autoaccept

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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

    private val BG = Color.parseColor("#080D16")
    private val CARD = Color.parseColor("#121A2A")
    private val CARD2 = Color.parseColor("#0E1626")
    private val ACCENT = Color.parseColor("#2BE08B")
    private val ACCENT_DIM = Color.parseColor("#153C2C")
    private val TEXT = Color.parseColor("#EAF2FF")
    private val MUTED = Color.parseColor("#7C8DB5")
    private val WARN = Color.parseColor("#FFB020")

    private lateinit var root: LinearLayout
    private lateinit var pill: TextView
    private lateinit var logView: TextView
    private lateinit var statView: TextView
    private lateinit var backendState: TextView

    private lateinit var etFare: EditText
    private lateinit var etKm: EditText
    private lateinit var etDelay: EditText
    private lateinit var etCool: EditText
    private lateinit var etMax: EditText
    private lateinit var etUrl: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var swEnabled: Switch
    private lateinit var swConfirm: Switch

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
        buildUi()
        swEnabled.isChecked = Cfg.enabled
        swConfirm.isChecked = Cfg.confirmCta
    }

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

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

    private fun card(pad: Int = 18): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = round(CARD, 20)
        c.setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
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
        e.setHintTextColor(Color.parseColor("#4E5D80"))
        e.textSize = 18f
        e.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        e.background = round(CARD2, 14, 1, Color.parseColor("#22304A"))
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
        v.background = round(Color.parseColor("#1A2437"), 12, 1, Color.parseColor("#28374F"))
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
        b.background = if (filled) round(ACCENT, 16) else round(Color.parseColor("#182337"), 16, 1, Color.parseColor("#2A3A56"))
        b.setPadding(dp(10), dp(15), dp(10), dp(15))
        b.setOnClickListener { onTap() }
        val lp = LinearLayout.LayoutParams(0, WRAP_CONTENT)
        lp.weight = 1f
        lp.rightMargin = dp(8)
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

    private val gatedViews = ArrayList<android.view.View>()
    private var lockView: android.view.View? = null
    private lateinit var etHero: android.widget.EditText

    private fun testHero(tv: android.widget.TextView) {
        Cfg.heroToken = etHero.text.toString().trim()
        Cfg.save(this)
        if (Cfg.heroToken.isBlank()) {
            tv.setTextColor(WARN); tv.text = "ยังไม่ได้ใส่ token"; return
        }
        tv.setTextColor(MUTED); tv.text = "กำลังตรวจ token..."
        Thread {
            val prof = HeroApi.profile()
            val jobs = if (prof.ok) HeroApi.transports() else HeroApi.Res(-1, "")
            val brief = if (jobs.ok) HeroApi.firstTransportBrief(jobs) else ""
            val name = HeroApi.driverName(prof)
            runOnUiThread {
                if (prof.ok) {
                    Cfg.heroName = name
                    Cfg.heroLastCheck = System.currentTimeMillis().toString()
                    Cfg.save(this)
                    tv.setTextColor(ACCENT)
                    tv.text = "✅ token ใช้ได้: " + (if (name.isBlank()) "(ไม่ทราบชื่อ)" else name) +
                            " | " + (if (jobs.ok) "ดึงงานได้: $brief" else "ดึงงานไม่ได้ ${jobs.code}")
                } else {
                    tv.setTextColor(WARN)
                    tv.text = "❌ ${prof.code}: " + prof.body.take(160)
                }
            }
        }.start()
    }

    private fun applyGate() {
        val ok = Cfg.backendToken.isNotEmpty()
        lockView?.visibility = if (ok) android.view.View.GONE else android.view.View.VISIBLE
        for (v in gatedViews) {
            v.visibility = if (ok) android.view.View.VISIBLE else android.view.View.GONE
        }
    }

    private fun buildUi() {
        val sc = ScrollView(this)
        sc.setBackgroundColor(BG)
        sc.isFillViewport = true
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(22) + statusBarHeight(), dp(18), dp(34))
        sc.addView(root)
        setContentView(sc)

        gatedViews.clear()
        fun addGated(v: android.view.View) { root.addView(v); gatedViews.add(v) }

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL

        val tl = LinearLayout(this)
        tl.orientation = LinearLayout.VERTICAL
        val title = label("KOKBOT", 27, TEXT, true)
        tl.addView(title)
        tl.addView(label("Auto Accept · KOKKOK Hero", 12, MUTED))
        head.addView(tl, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        pill = label("● OFF", 13, Color.parseColor("#FF6B6B"), true)
        pill.gravity = Gravity.CENTER
        pill.setPadding(dp(14), dp(7), dp(14), dp(7))
        pill.background = round(Color.parseColor("#2A1620"), 20)
        head.addView(pill)
        root.addView(head)

        val gap = Space(this)
        gap.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(18))
        root.addView(gap)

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
        m.addView(label("แตะเปิดเพื่อสแกนออเดอร์ตลอดเวลา (ต้องเปิดสิทธิ์เข้าถึง)", 12, MUTED))
        addGated(m)

        val p1 = card()
        p1.addView(sectionTitle("ราคาที่รับขั้นต่ำ (₭)"))
        p1.addView(label("ต่ำกว่านี้ = ข้ามทันที ไม่เสียเวลาคลิก", 12, MUTED))
        etFare = field(Cfg.minFare.toString(), "25000", true)
        p1.addView(etFare)
        p1.addView(chipRow(listOf(
            "20,000" to fun() { etFare.setText("20000") },
            "25,000" to fun() { etFare.setText("25000") },
            "35,000" to fun() { etFare.setText("35000") },
            "50,000" to fun() { etFare.setText("50000") }
        )))
        addGated(p1)

        val p2 = card()
        p2.addView(sectionTitle("ระยะทางขั้นต่ำ (กม.)"))
        p2.addView(label("รับเฉพาะออเดอร์ที่ไกลกว่าหรือเท่ากับค่านี้", 12, MUTED))
        etKm = field(Cfg.minKm.toString(), "0", true)
        p2.addView(etKm)
        p2.addView(chipRow(listOf(
            "ไม่จำกัด" to fun() { etKm.setText("0") },
            "1 กม." to fun() { etKm.setText("1") },
            "3 กม." to fun() { etKm.setText("3") },
            "5 กม." to fun() { etKm.setText("5") },
            "10 กม." to fun() { etKm.setText("10") }
        )))
        addGated(p2)

        val p3 = card()
        p3.addView(sectionTitle("กดยืนยัน เอิ้นรถ อัตโนมัติ"))
        p3.addView(label("รับออเดอร์แล้วกด CTA ต่อทันที (ความเร็วสูง)", 12, MUTED))
        swConfirm = Switch(this)
        swConfirm.text = "เปิดกด CTA อัตโนมัติ"
        swConfirm.textSize = 14f
        swConfirm.setTextColor(TEXT)
        swConfirm.thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        swConfirm.trackTintList = android.content.res.ColorStateList.valueOf(ACCENT_DIM)
        swConfirm.setPadding(0, dp(10), 0, dp(6))
        p3.addView(swConfirm)
        etDelay = field(Cfg.ctaDelayMs.toString(), "0", true)
        p3.addView(etDelay)
        p3.addView(label("หน่วงก่อนกด CTA (ms) · 0 = เร็วที่สุด", 12, MUTED))
        p3.addView(chipRow(listOf(
            "0 ms" to fun() { etDelay.setText("0") },
            "50" to fun() { etDelay.setText("50") },
            "100" to fun() { etDelay.setText("100") },
            "200" to fun() { etDelay.setText("200") },
            "500" to fun() { etDelay.setText("500") }
        )))
        addGated(p3)

        val p4 = card()
        p4.addView(sectionTitle("ความเร็ว / ความถี่"))
        p4.addView(label("หน่วงระหว่างสแกน (ms)", 12, MUTED))
        etCool = field(Cfg.cooldownMs.toString(), "600", true)
        p4.addView(etCool)
        p4.addView(chipRow(listOf(
            "300" to fun() { etCool.setText("300") },
            "600" to fun() { etCool.setText("600") },
            "1000" to fun() { etCool.setText("1000") },
            "2500" to fun() { etCool.setText("2500") }
        )))
        p4.addView(label("จำนวนครั้งสูงสุดต่อนาที", 12, MUTED))
        etMax = field(Cfg.maxPerMinute.toString(), "60", true)
        p4.addView(etMax)
        addGated(p4)

        val p5 = card()
        p5.addView(sectionTitle("บอทเดิม · Backend API"))
        p5.addView(label("POST /api/login · GET /api/check · /api/users", 11, MUTED))
        etUrl = field(Cfg.backendUrl, "http://host:5050", false)
        etUrl.textSize = 14f
        p5.addView(etUrl)
        p5.addView(label("ชื่อผู้ใช้", 12, MUTED))
        etUser = field(Cfg.backendUser, "username", false)
        etUser.textSize = 15f
        p5.addView(etUser)
        p5.addView(label("รหัสผ่าน", 12, MUTED))
        etPass = field(Cfg.backendPass, "password", false)
        etPass.textSize = 15f
        etPass.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        p5.addView(etPass)
        val bstate = label(if (Cfg.backendToken.isEmpty()) "ยังไม่เชื่อมต่อ" else Cfg.backendMsg, 12,
            if (Cfg.backendToken.isEmpty()) MUTED else ACCENT)
        backendState = bstate
        bstate.setPadding(0, dp(10), 0, dp(10))
        p5.addView(bstate)
        p5.addView(row(
            button("เข้าสู่ระบบเดิม", true) { doLogin() },
            button("ตรวจอายุ", false) { doCheck() }
        ))
        root.addView(p5)

        val lockCard = card()
        lockCard.addView(sectionTitle("🔒 ต้องเข้าสู่ระบบก่อน"))
        lockCard.addView(label("ล็อกอินด้วยบัญชีบอทเดิม (ปุ่ม \"เข้าสู่ระบบเดิม\" ด้านบน) ให้สำเร็จก่อน จึงจะตั้งค่าราคา/กิโล/ความไว และเปิดใช้งานบอทได้", 12, MUTED))
        root.addView(lockCard)
        lockView = lockCard

        val p6 = card()
        p6.addView(sectionTitle("สถิติ & บันทึกสด"))
        statView = label("", 12, MUTED)
        statView.setPadding(0, dp(6), 0, dp(10))
        p6.addView(statView)
        logView = TextView(this)
        logView.setTextColor(Color.parseColor("#9FE8C6"))
        logView.textSize = 10f
        logView.typeface = Typeface.MONOSPACE
        logView.background = round(Color.parseColor("#0A1524"), 12)
        logView.setPadding(dp(12), dp(10), dp(12), dp(10))
        p6.addView(logView)
        addGated(p6)

        addGated(row(
            button("บันทึกการตั้งค่า", true) { saveAll() },
            button("สิทธิ์เข้าใช้งาน", false) { openA11y() }
        ))
        val gap2 = Space(this)
        gap2.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(12))
        addGated(gap2)
        val heroCard = card()
        heroCard.addView(sectionTitle("API จริง (เหมือนแอพเดิม)"))
        heroCard.addView(label("วาง Bearer token ของ Kokok Hero ที่ดักได้จาก traffic — ใช้ได้กับ /accounts/* และ /transports/* โดยไม่ต้องมี App Check", 12, MUTED))
        etHero = field(Cfg.heroToken, "hero Bearer token", false)
        heroCard.addView(etHero)
        val heroState = label(
            if (Cfg.heroToken.isBlank()) "ยังไม่มี token — งานจะยังไม่ยิงบิดจริง" else "มี token แล้ว: " + (if (Cfg.heroName.isBlank()) "ยังไม่ตรวจ" else Cfg.heroName),
            12, if (Cfg.heroToken.isBlank()) WARN else ACCENT
        )
        heroCard.addView(row(
            button("ตรวจ token + ดูงาน", true) { testHero(heroState) },
            button("ล้าง token", false) { etHero.setText(""); Cfg.heroToken = ""; Cfg.heroName = ""; Cfg.save(this); heroState.setTextColor(WARN); heroState.text = "ล้าง token แล้ว" }
        ))
        heroCard.addView(heroState)
        addGated(heroCard)

        addGated(row(
            button("เปิดแอปคนขับ", false) { openDriver() },
            button("บันทึก & สแกนใหม่", false) { saveAll(); rescan() }
        ))
        applyGate()
    }

    private fun num(e: EditText, def: Long): Long = e.text.toString().trim().toLongOrNull() ?: def

    private fun saveAll() {
        var fare = num(etFare, Cfg.minFare)
        if (fare < 0) fare = 0
        var km = etKm.text.toString().trim().toDoubleOrNull() ?: 0.0
        if (km < 0) km = 0.0
        var delay = num(etDelay, Cfg.ctaDelayMs)
        if (delay < 0) delay = 0
        var cool = num(etCool, Cfg.cooldownMs)
        if (cool < 0) cool = 0
        var mx = num(etMax, Cfg.maxPerMinute.toLong()).toInt()
        if (mx < 0) mx = 0
        Cfg.heroToken = etHero.text.toString().trim()

        Cfg.minFare = fare
        Cfg.minKm = km
        Cfg.ctaDelayMs = delay
        Cfg.cooldownMs = cool
        Cfg.maxPerMinute = mx
        Cfg.confirmCta = swConfirm.isChecked
        Cfg.enabled = swEnabled.isChecked
        Cfg.backendUrl = etUrl.text.toString().trim()
        Cfg.backendUser = etUser.text.toString().trim()
        Cfg.backendPass = etPass.text.toString()
        Cfg.save(this)
        toast("บันทึกแล้ว · ₭" + Cfg.minFare + " · " + Cfg.minKm + " กม. · CTA " + Cfg.ctaDelayMs + "ms")
        refreshLive()
    }

    private fun doLogin() {
        saveAll()
        backendState.setTextColor(MUTED)
        backendState.text = "กำลังเชื่อมต่อ..."
        Backend.login(this) { ok, msg ->
            ui.post {
                backendState.setTextColor(if (ok) ACCENT else WARN)
                backendState.text = msg
                applyGate()
            }
        }
    }

    private fun doCheck() {
        saveAll()
        backendState.setTextColor(MUTED)
        backendState.text = "กำลังตรวจสอบ..."
        Backend.check(this) { ok, msg ->
            ui.post {
                backendState.setTextColor(if (ok) ACCENT else WARN)
                backendState.text = msg
                applyGate()
            }
        }
    }

    private fun openA11y() {
        try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Throwable) {
            toast("เปิดการตั้งค่าไม่ได้")
        }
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

    private fun refreshLive() {
        val on = (AutoAcceptService.instance != null) && Cfg.enabled
        pill.text = if (on) "● LIVE" else "● OFF"
        pill.setTextColor(if (on) ACCENT else Color.parseColor("#FF6B6B"))
        pill.background = round(if (on) Color.parseColor("#0F2A20") else Color.parseColor("#2A1620"), 20)
        statView.text = "บริการ " + (if ((AutoAcceptService.instance != null)) "เชื่อมต่อ" else "ขาด") +
            " · ราคา " + Cfg.minFare + " · ระยะ " + Cfg.minKm + " กม." +
            " · CTA " + (if (Cfg.confirmCta) Cfg.ctaDelayMs.toString() + "ms" else "ปิด") +
            " · backend " + (if (Cfg.backendToken.isEmpty()) "-" else "มี token")
        val lg = LogStore.tail(8)
        logView.text = if (lg.isEmpty()) "ยังไม่มีเหตุการณ์" else lg
    }
}
