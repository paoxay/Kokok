# KokBot AutoAccept (โหมด A: AccessibilityService, ไม่ต้องรูท)

อ่าน node tree ของแอพจริง `com.coconutsilo.kokkokexpress.driver` → หาข้อความราคา →
เทียบเกณฑ์ขั้นต่ำ → กดปุ่มรับงานด้วย `ACTION_CLICK` หรือ `dispatchGesture`

**ไม่แก้ไข APK เป้าหมาย** → ลายเซ็น/AppCheck/Play Integrity ของแอพจริงยังสมบูรณ์

## 1) Build
ต้องมี JDK 17 + Android SDK (compileSdk 34)

```bash
cd kokbot-autoaccept
gradle assembleDebug          # หรือเปิดใน Android Studio แล้วกด Run
# ผลลัพธ์: app/build/outputs/apk/debug/app-debug.apk
```

## 2) ติดตั้ง + เปิดใช้งาน
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.kokbot.autoaccept/.MainActivity
```
ในแอพ กด **"เปิดการตั้งค่า Accessibility"** → เลือก **KokBot AutoAccept** → เปิดสวิตช์
(บน MIUI/ColorOS ต้องAllowed "แสดงหน้าต่างขณะรันพื้นหลัง" + ปิด battery optimization)

จากนั้นเปิดแอพคนขับ KOKKOK ตามปกติ — service จะเริ่มสแกนหน้าจอเอง

## 3) ตั้งค่า
ในหน้าแอพ: ราคาขั้นต่ำ / ราคาสูงสุด / cooldown / จำนวนกดต่อนาที / dry-run
ค่าเก็บใน `SharedPreferences` ชื่อ `kokbot_cfg`

### ผ่าน HTTP control (สำหรับ bot-server)
```bash
adb forward tcp:8787 tcp:8787
curl http://127.0.0.1:8787/status
curl "http://127.0.0.1:8787/config?minFare=25000&maxFare=80000&dryRun=1&cooldownMs=6000&maxPerMinute=20"
curl "http://127.0.0.1:8787/enable?on=1"
curl "http://127.0.0.1:8787/log?n=80"
```
(ทำงานเฉพาะ loopback 127.0.0.1 เท่านั้น ไม่เปิดสู่วงนอก)

## 4) ลอจิกการกด
1. `onAccessibilityEvent` กรองเฉพาะ package เป้าหมาย + debounce 110ms
2. เดิน node tree หา node ที่ข้อความเป็นราคา (`₭ 25,000`, `25,000 K`, `25K`, `25.000 LAK`)
3. `PriceParser` แปลงเป็นตัวเลข (รองรับตัวคั่นหลักพัน + ตัวคูณ K)
4. ไล่ ancestor ขึ้นไป ≤7 ชั้น จนเจอ "การ์ด" ที่มีปุ่มข้อความเข้าเกณฑ์ (`ຮັບວຽກ`, `ຮັບ`, `ຕົກລົງ`, `Accept`, …)
5. ตรวจ dedup signature (orderId ถ้ามี ไม่งั้นใช้ price+bounds+hash) TTL 5 นาที
6. ตรวจ rate limit (cooldown + ต่อนาที) → กดด้วย `ACTION_CLICK` บน clickable ancestor
   ถ้าไม่มี ให้ `dispatchGesture` คลิกกลางขอบเขต + jitter
7. หลังกดสำเร็จ เปิดหน้าต่าง 9 วินาที เพื่อกดปุ่มยืนยัน (confirm dialog) ให้อัตโนมัติ

## 5) ความเสี่ยง / ข้อควรระวัง
- แอพบางตัวตรวจ `AccessibilityManager.getEnabledAccessibilityServiceList()` → อาจถูก détect
  (ถ้าพบว่าแอพเช็ค ให้เปลี่ยนไปโหมด B = root + Frida ซึ่งไม่โดน)
- อย่าตั้ง `maxPerMinute` สูงเกิน 25–30 (พฤติกรรมผิดมนุษย์ → เสี่ยงถูกระงับบัญชี)
- ใช้ dry-run 1–2 วันแรก ดู log ว่าจับราคาถูกต้องก่อนเปิดกดจริง
- ปุ่ม "ยืนยัน" ของ dialog บางรุ่นอาจเป็น text ว่าง → ใช้ contentDescription (>ปรับ `strong` list ได้)

## 6) ไฟล์
| ไฟล์ | หน้าที่ |
|---|---|
| `AutoAcceptService.kt` | service หลัก: สแกน/หา/กด |
| `PriceParser.kt` | แยกตัวเลขราคา + order id |
| `Cfg.kt` | ค่าตั้ง + status JSON |
| `LogStore.kt` | ring buffer + logcat + ไฟล์ `files/autoaccept.log` |
| `CtrlServer.kt` | HTTP control 127.0.0.1:8787 |
| `MainActivity.kt` | หน้าจอตั้งค่า + ดู log |

## 7) อัปเดต: กรองระยะทาง / ราคาต่อ กม. / โซน + Dump UI

### พารามิเตอร์ใหม่
| ชื่อ | ความหมาย | ตัวอย่าง |
|---|---|---|
| `minFare` | ราคารับขั้นต่ำ | `25000` |
| `maxFare` | ราคารับสูงสุด (0 = ไม่จำกัด) | `120000` |
| `minPerKm` | **ราคาต่อ กม. ขั้นต่ำ** (0 = ไม่กรอง) | `8000` |
| `maxDistanceKm` | ระยะทางสูงสุดที่รับ (0 = ไม่กรอง) | `6` |
| `zones` | คำที่การ์ดต้องมี (คั่นด้วย `|`, ว่าง = ไม่กรอง) | `ດົງດົກ|ສີສັດຕະນາກ` |
| `dryRun` | 1 = ไม่กดจริง แค่ log | `1` |
| `cooldownMs` | เว้นระหว่างกด (ms) | `6000` |
| `maxPerMinute` | เพดานกดต่อนาที | `20` |

ตัวอย่าง:
```bash
curl "http://127.0.0.1:8787/config?minFare=25000&minPerKm=8000&maxDistanceKm=6&dryRun=1"
curl "http://127.0.0.1:8787/config?zones=%E0%BA%94%E0%BA%BB%E0%BA%87%E0%BA%94%E0%BA%BB%E0%BA%81"
```

ลอจิกกรอง (ทำก่อนกด):
1. ราคา ≥ `minFare` และ ≤ `maxFare`
2. ถ้า `zones` ไม่ว่าง → การ์ดต้องมีคำใดคำหนึ่ง
3. ถ้าเจอระยะทาง (`3.2 km`) → `maxDistanceKm` และ `minPerKm` ต้องผ่าน
4. ยังต้องมีปุ่มรับงานในการ์ดเดียวกัน

### Dump UI เพื่อ calibrate
```bash
adb forward tcp:8787 tcp:8787
curl -s http://127.0.0.1:8787/dump > dump.json
python ../tools/calibrate.py dump.json --min 25000
```
ผลลัพธ์บอกว่า node ไหนถูกมองเป็นราคา, แปลงได้เท่าไร, และเจอปุ่มรับงานกี่ปุ่ม
ถ้า `NO MATCH` → เอา dump.json มาให้ผมปรับ `looksLikePrice()` / keyword ให้ตรง UI จริง

### ปัญหา adb ค้าง
ถ้า `adb devices` ค้าง: เปิด cmd ปกติแล้วรัน
```
adb kill-server
adb start-server
adb devices
```
(ถ้ายังค้าง ให้ถอดสาย USB แล้วเสียบใหม่ / เปลี่ยนพอร์ต / ปิด-เปิด USB debugging)

## 4) เชื่อมต่อหลังบ้านบอทเดิม (KOKOK Bot Login Server)

แอปนี้ใช้ endpoint เดิมของบอทเก่า โดยทำสัญญาตาม `bot-server/app.py` ตรงทุกจุด
(ล็อกอิน + อายุการใช้งาน เหมือนเดิม)

```
POST /api/login
  headers: X-Bot-Version: <YYYY.MM.DD>   (ต้อง >= config.min_bot_version)
           X-Bot-Product: kokok
  body:    {"username":"...","password":"...","device_id":"<ANDROID_ID>","app":"kokok"}
  200  -> {"token":"...","expires_in":604800,"user_expires_at":"forever","role":"admin",
           "features":"blacklist,shield","product":"kokok",
           "config":{"min_bot_version":"2026.10.21","bid_delay":110,"bid_delay_locked":true,
                     "blacklist_shield":true,"announce":"..."}}
  403  -> {"error":"device_not_approved"}  เครื่องใหม่ ต้องอนุมัติใน /sysadmin
          {"error":"expired"}              เวอร์ชันแอปเก่าเกินไป
  401  -> {"error":"Invalid username or password"}

GET /api/check
  headers: Authorization: Bearer <token>, X-Bot-Version, X-Bot-Product
  200 -> {"valid":true,"expires_at":"forever","role":"admin","features":"blacklist,shield"}
```

- `device_id` = `Settings.Secure.ANDROID_ID` ของเครื่อง (1 บัญชี = 1 เครื่อง,
  เครื่องใหม่ต้องกดอนุมัติในหน้า `/sysadmin` ของเซิร์ฟเวอร์)
- `X-Bot-Version` ถูกอัปเดตอัตโนมัติจาก `config.min_bot_version` ที่เซิร์ฟเวอร์ส่งกลับมา
  (เก็บใน `Cfg.botVersion`) จึงไม่ถูกบล็อกเมื่อเซิร์ฟเวอร์อัปเวอร์ชัน
- ค่า `bid_delay` + `bid_delay_locked` จากเซิร์ฟเวอร์ถูกนำมาใช้เป็น
  `Cfg.ctaDelayMs` และเปิด `Cfg.confirmCta` อัตโนมัติ → กดรับงานแล้วรอตามเวลาจริง
  ของบอทเดิม (110 ms) แล้วกดปุ่ม "เอิ้นรถ" ต่อทันที
- อายุการใช้งานแสดงตามที่เซิร์ฟเวอร์ตอบ (`user_expires_at` / `expires_at`)

## 5) HTTP Control API (ในเครื่อง)
```
GET  /status    ดูสถานะ + ค่าตั้งค่าทั้งหมด (รวม botVersion, deviceId, expiresAt, role, backendLoggedIn)
GET  /log       ดู log การสแกน/กดรับงานล่าสุด
GET  /events    บันทึกเหตุการณ์กดรับงาน (orders.jsonl)
GET  /enable?on=1   เปิดการทำงาน (on=0 = ปิด)
GET  /config?minKm=3&dryRun=0
                ตั้งค่า: minFare maxFare cooldownMs(200-120000) maxPerMinute minPerKm
                maxDistanceKm minKm dryRun genericCta zones backendUrl
                scanMs (50-500 debounce สแกน) dedupMs (5000-600000 จำการ์ดกันซ้ำ)

### ตั้งค่าในแอป (หลักการ)
- UI มีเฉพาะที่คนขับต้องตัดสินใจ: **ราคาขั้นต่ำ** และ **ระยะขั้นต่ำ** เท่านั้น
- **ເອີ້ນລົດ (เอิ้นรถ) กดทันทีเสมอ** — owner fix 0ms ตายตัว ไม่มีตัวตั้ง (2026-12-04)
- ค่าเทคนิคถูกซ่อน ใช้ค่ามาตรฐาน: cooldown 500ms · สูงสุด 30 ครั้ง/นาที ·
  สแกน 80ms · จำการ์ดกันซ้ำ 60 วิ — เจ้าของปรับได้ผ่าน /config ข้างบน
GET  /scan      บังคับสแกนหน้าจอรอบใหม่
GET  /dump      dump UI tree ปัจจุบัน (calibrate)
GET  /recs, /rec?name=...   รายการ/เนื้อหาไฟล์ UI ที่บันทึกไว้
```
ดีฟอลต์พอร์ต 8787 (`CtrlServer`)

### ล็อกอินก่อนใช้งาน (บังคับ)
บอทจะ**ไม่สแกน/ไม่กดรับงาน** จนกว่าจะล็อกอินผ่าน Backend API สำเร็จ
**หน้าแอปเปิดมาเป็นหน้าล็อกอินก่อน** — ล็อกอินสำเร็จจึงเห็นเมนูตั้งค่าทั้งหมด
(มีปุ่ม "ออกจากระบบ" ในการ์ดบัญชีเพื่อกลับมาหน้าล็อกอิน)
- ระหว่างที่ยังไม่ล็อกอิน ไอคอนสถานะจะแสดง `● LOCKED`
- service ตรวจ token กับเซิร์ฟเวอร์ทุก 15 นาที — ถ้าบัญชีหมดอายุ/ถูกปิด
  token จะถูกล้าง บอทล็อกตัวเองทันที และหน้าแอปดีดกลับหน้าล็อกอิน
- ออฟไลน์ชั่วคราว (เน็ตสะดุด) ไม่ตัดสิทธิ์ — รอตรวจใหม่รอบถัดไป

### ความเสถียร (แก้ "กดครั้งเดียวแล้วเงียบ")
- **กัน debounce starvation**: เดิม event ถี่ๆ ทำให้ scan ถูกเลื่อนออกไปเรื่อยๆ —
  ตอนนี้ scan ที่จอดรอไว้แล้วรันตามเวลาเสมอ (ตั้ง `scanMs` ได้ 50-500, ดีฟอลต์ 80)
- **จำการ์ดเฉพาะที่กดสำเร็จแล้ว**: ถ้าปุ่มยังไม่โผล่/โดน rate limit/กดไม่เข้า
  รอบสแกนถัดไปลองใหม่อัตโนมัติ (เดิมจำก่อนกด = พลาดถาวร 5 นาที)
- **ระยะจำกันซ้ำปรับได้**: `dedupMs` (5 วิ - 10 นาที, ดีฟอลต์ 60 วิ)
- **กด CTA ยืนยันในชีตที่ไม่มีราคา**: เพิ่ม tryCtaConfirm/กู้สถานะใน branch จอไม่มีราคา
- **BACK กู้สถานะปลอดภัยขึ้น**: ทำงานเฉพาะ 2 นาทีหลังกดรับ และล้าง seen เมื่อกลับลิสต์
- ปุ่ม "บันทึก & สแกนใหม่" และ `/scan` ล้าง seen ให้พิจารณาการ์ดใหม่ทั้งหมด
