package com.kokbot.autoaccept

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import java.io.File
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
    }

    private val handler = Handler(Looper.getMainLooper())
    private val seen = Collections.synchronizedMap(HashMap<String, Long>())
    private val clickTimes = Collections.synchronizedList(ArrayList<Long>())
    private var pendingConfirmUntil = 0L
    private var lastScanAt = 0L
    private var lastUiHash = 0
    private val CTA_LABEL = "ເອີ້ນລົດ"
    private var lastBackAt = 0L
    private var confirmAt = 0L
    private var confirmDone = true
    private var recCount = 0

    private val scanTask = Runnable {
        try {
            scan(rootInActiveWindow)
        } catch (t: Throwable) {
            LogStore.add("scan error: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        LogStore.init(this)
        Cfg.init(this)
        LogStore.add("service connected | target=${Cfg.TARGET_PKG} minFare=${Cfg.minFare} dryRun=${Cfg.dryRun}")
        CtrlServer.start(this)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        CtrlServer.stop()
        LogStore.add("service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        CtrlServer.stop()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != Cfg.TARGET_PKG) return
        if (!Cfg.enabled) return
        val now = System.currentTimeMillis()
        if (now - lastScanAt < 60) return
        lastScanAt = now
        handler.removeCallbacks(scanTask)
        handler.postDelayed(scanTask, 110)
        maybeRecord(rootInActiveWindow)
        // ระหว่างหน้าต่างยืนยันผล ให้สแกนถี่ขึ้นเพื่อกดปุ่มยืนยัน
        if (now < pendingConfirmUntil) {
            handler.postDelayed(scanTask, 500)
        }
    }

    /** บันทึก UI tree ลงไฟล์เมื่อหน้าจอเปลี่ยน (เก็บ 40 ไฟล์ล่าสุด) */
    private fun maybeRecord(rootNode: AccessibilityNodeInfo?) {
        if (!Cfg.record || rootNode == null) return
        val sb = StringBuilder()
        dumpNode(rootNode, 0, sb)
        if (sb.length < 80) return
        val h = sb.toString().hashCode()
        if (h == lastUiHash) return
        lastUiHash = h
        try {
            val dir = File(filesDir, "ui")
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, "ui_" + System.currentTimeMillis() + ".txt")
            f.writeText(sb.toString())
            recCount++
            val all = dir.listFiles()
            if (all != null && all.size > 40) {
                all.sortedBy { x -> x.name }.take(all.size - 40).forEach { x -> x.delete() }
            }
        } catch (e: Exception) {
            LogStore.add("record fail: " + e.message)
        }
    }

    // ---------- core ----------

    private fun scan(root: AccessibilityNodeInfo?) {
        if (root == null || !Cfg.enabled) return
        purgeSeen()

        val priceNodes = ArrayList<AccessibilityNodeInfo>()
        collectPriceNodes(root, priceNodes, 0)
        if (priceNodes.isEmpty()) {
            tryConfirmDialog(root)
            return
        }

        var clicks = 0
        for (priceNode in priceNodes) {
            if (clicks >= MAX_CLICK_PER_SCAN) break
            val price = PriceParser.parse(priceNode.text?.toString() ?: priceNode.contentDescription?.toString()) ?: continue
            if (price < Cfg.minFare) continue
            if (price > Cfg.maxFare) continue

            val card = findCard(priceNode) ?: continue
            val cardTxt = cardText(card)
            if (Cfg.zones.isNotEmpty() && Cfg.zones.none { cardTxt.contains(it, true) }) continue
            val dist = PriceParser.distanceKm(cardTxt)
            if (dist != null && Cfg.maxDistanceKm > 0 && dist > Cfg.maxDistanceKm) {
                LogStore.add("SKIP far ${dist}km > ${Cfg.maxDistanceKm} (${fmt(price)})")
                continue
            }
            if (dist != null && dist >= 0.5 && Cfg.minPerKm > 0) {
                val perKm = (price / dist).toLong()
                if (perKm < Cfg.minPerKm) {
                    LogStore.add("SKIP low per-km ${perKm}/km < ${Cfg.minPerKm} (${fmt(price)} / ${dist}km)")
                    continue
                }
            if (dist != null && Cfg.minKm > 0 && dist < Cfg.minKm) {
                LogStore.add("SKIP short ${dist}km < ${Cfg.minKm}km (${fmt(price)})")
                continue
            }
            }
            val sig = signature(card, price, cardTxt)
            if (seen.containsKey(sig)) continue
            seen[sig] = System.currentTimeMillis()
            LogStore.seenCount++

            val button = findAcceptButton(card)
            if (button == null) {
                LogStore.add("PRICE ${fmt(price)} but no accept button in card")
                continue
            }
            val label = (button.text ?: button.contentDescription ?: "?").toString()

            if (!rateOk()) {
                LogStore.add("RATE LIMIT hit, skip ${fmt(price)}")
                return
            }
            if (Cfg.dryRun) {
                LogStore.add("DRY-RUN would click [$label] price=${fmt(price)}")
                continue
            }

            if (clickNode(button)) {
                clicks++
                LogStore.clickCount++
                pendingConfirmUntil = System.currentTimeMillis() + 9_000L
                LogStore.add("CLICKED [$label] price=${fmt(price)} sig=$sig")
                confirmAt = System.currentTimeMillis() + Cfg.ctaDelayMs
                confirmDone = false
                pendingConfirmUntil = maxOf(pendingConfirmUntil, confirmAt + 7000L)
                LogStore.event(
                    listOf(
                        System.currentTimeMillis().toString(),
                        price.toString(),
                        (dist ?: 0.0).toString(),
                        label.filter { it.code >= 32 },
                        sig
                    ).joinToString(9.toChar().toString())
                )
            } else {
                LogStore.add("CLICK FAILED [$label] price=${fmt(price)}")
            }
        }
        if (clicks == 0) tryConfirmDialog(root)
        if (clicks == 0) tryCtaConfirm(root)
        if (clicks == 0) recoverIfStuck(root)
    }

    private fun collectPriceNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (node == null || depth > 40) return
        val text = node.text?.toString() ?: node.contentDescription?.toString()
        if (!text.isNullOrBlank() && looksLikePrice(text) && PriceParser.parse(text) != null) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectPriceNodes(node.getChild(i), out, depth + 1)
        }
    }

    private fun looksLikePrice(t: String): Boolean {
        if (t.length > 40) return false
        val hasCurrency = Regex("""(?i)(₭|LAK|KIP|ກີບ|kip|lak|k\b|฿|baht|thb)""").containsMatchIn(t)
        val hasDigits = Regex("\\d").containsMatchIn(t)
        if (hasCurrency && hasDigits) return true
        // กรณีแอพโชว์เฉพาะตัวเลขล้วน เช่น "25,000"
        return Regex("""^\d{1,3}([.,]\d{3})+$""").matches(t.trim())
    }

    private fun findCard(priceNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = priceNode
        var depth = 0
        var best: AccessibilityNodeInfo? = null
        while (cur != null && depth < MAX_ANCESTOR_DEPTH) {
            if (findAcceptButton(cur) != null) {
                best = cur
                break
            }
            cur = cur.parent
            depth++
        }
        return best ?: priceNode.parent ?: priceNode
    }

    private fun findAcceptButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val candidates = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        walk(root, 0) { n ->
            val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: return@walk
            if (label.isEmpty() || label.length > 24) return@walk
            var score = 0
            for (kw in Cfg.acceptKeywords) {
                if (label.equals(kw, true)) { score = 100; break }
                if (label.contains(kw, true)) score = max(score, 60)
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
                return b
            }
        }
        if (candidates.isEmpty()) return null
        return candidates.sortedWith(compareByDescending<Pair<AccessibilityNodeInfo, Int>> { it.second }
            .thenBy { area(it.first) }).first().first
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

    /** ถ้าค้างอยู่ที่ชีตรายละเอียดที่ไม่มีปุ่มรับงาน ให้กด back กลับลิสต์ */
    private fun recoverIfStuck(root: AccessibilityNodeInfo?) {
        val now = System.currentTimeMillis()
        if (now < pendingConfirmUntil) return
        if (now - lastBackAt < 15000L) return
        var hasAccept = false
        var hasCta = false
        walk(root, 0) { n ->
            val l = ((n.text ?: n.contentDescription)?.toString() ?: "").trim()
            if (l.isNotEmpty() && Cfg.acceptKeywords.any { l.contains(it) }) hasAccept = true
            if (l == "ເອີ້ນລົດ") hasCta = true
        }
        if (!hasAccept && hasCta) {
            lastBackAt = now
            performGlobalAction(GLOBAL_ACTION_BACK)
            LogStore.add("BACK: sheet without accept button -> returned to list")
        }
    }

    /** กด CTA ยืนยันของชีต (ເອີ້ນລົດ) ทันทีหลังรับออเดอร์ ตามเวลาที่ตั้งไว้ (ms) */
    private fun tryCtaConfirm(root: AccessibilityNodeInfo?) {
        if (!Cfg.confirmCta || confirmDone) return
        val now = System.currentTimeMillis()
        if (now < confirmAt) return
        if (now > confirmAt + 8000L) { confirmDone = true; return }
        var target: AccessibilityNodeInfo? = null
        walk(root, 0) { n ->
            if (target != null) return@walk
            val l = ((n.text ?: n.contentDescription)?.toString() ?: "").trim()
            if (l == CTA_LABEL && (n.isClickable || hasClickableAncestor(n))) target = n
        }
        val t = target ?: return
        val dt = now - confirmAt
        if (clickNode(t)) {
            confirmDone = true
            pendingConfirmUntil = 0L
            LogStore.add("CONFIRM CLICKED [$CTA_LABEL] +${dt}ms")
        }
    }

    private fun tryConfirmDialog(root: AccessibilityNodeInfo) {
        if (System.currentTimeMillis() > pendingConfirmUntil) return
        val strong = mutableListOf("ยืนยัน", "ຢືນຢັນ", "ຕົກລົງ", "Confirm", "Yes", "OK")
        if (Cfg.confirmCta) strong.add("ເອີ້ນລົດ")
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
        synchronized(seen) {
            val it = seen.entries.iterator()
            while (it.hasNext()) if (now - it.next().value > 300_000L) it.remove()
        }
    }

    private fun rateOk(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(clickTimes) {
            clickTimes.removeAll { now - it > 60_000L }
            if (Cfg.maxPerMinute > 0 && clickTimes.size >= Cfg.maxPerMinute) return false
            if (clickTimes.isNotEmpty() && now - clickTimes.last() < Cfg.cooldownMs) return false
            clickTimes.add(now)
            return true
        }
    }

    private fun fmt(v: Long): String = String.format("%,d", v)

    fun forceScan() {
        handler.post(scanTask)
    }
}
