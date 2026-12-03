package com.kokbot.autoaccept

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

object LogStore {
    private const val TAG = "KokBot"
    private val buf = Collections.synchronizedList(ArrayList<String>(512))
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile var clickCount: Int = 0
    @Volatile var seenCount: Int = 0

    @Volatile private var file: java.io.File? = null

    fun init(ctx: Context) {
        file = java.io.File(ctx.filesDir, "autoaccept.log")
    }

    fun add(msg: String) {
        val line = fmt.format(Date()) + "  " + msg
        if (buf.size > 400) buf.removeAt(0)
        buf.add(line)
        Log.i(TAG, msg)
        try {
            file?.appendText(line + "\n")
        } catch (_: Throwable) {
        }
    }

    /** บันทึกเหตุการณ์ออเดอร์แบบ JSONL (ไว้ทำสถิติ/ตรวจย้อนหลัง) */
    fun event(json: String) {
        try {
            val f = java.io.File(file?.parentFile ?: return, "orders.jsonl")
            f.appendText(json + 10.toChar())
        } catch (_: Throwable) {
        }
    }

    fun events(n: Int = 50): String {
        return try {
            val f = java.io.File(file?.parentFile ?: return "[]", "orders.jsonl")
            if (!f.exists()) return "[]"
            val all = f.readLines()
            val from = maxOf(0, all.size - n)
            all.subList(from, all.size).joinToString(10.toChar().toString())
        } catch (_: Throwable) {
            "[]"
        }
    }

    fun tail(n: Int = 60): String {
        val snapshot = synchronized(buf) { ArrayList(buf) }
        val from = maxOf(0, snapshot.size - n)
        return snapshot.subList(from, snapshot.size).joinToString("\n")
    }

    fun clear() {
        synchronized(buf) { buf.clear() }
    }
}
