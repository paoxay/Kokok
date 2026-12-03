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

## 6) API จริงของ Kokok Hero + ผลวิเคราะห์ "ด่านตรวจ" (black-box, ยืนยันแล้ว)

Base: `https://api.kkmove.laosmartmobility.com/hero/v3.2`
Header fingerprint ของแอปเดิม (ถอดจาก smali `HttpClient.smali` ของบอทเก่า):
`User-Agent: okhttp/4.12.0`, `Accept: application/json, text/plain, * (all)`, `Content-Type: application/json`

| endpoint | ต้องมี Bearer | ต้องมี App Check | ผลทดสอบ |
|---|---|---|---|
| `POST /auth/signin` | – | **ใช่** | ไม่มี → `APP_INTEGRITY_TOKEN_MISSING`; มีแต่ปลอม → `APP_INTEGRITY_CHECK_FAILED` |
| `GET /accounts/profile` | ใช่ | **ไม่** | ไม่มี token → `401 INVALID_TOKEN` (ไม่แตะ App Check) |
| `GET /transports?annotations=distance` | ใช่ | **ไม่** | ใช้งานได้ด้วย Bearer |
| `POST /transports/{tid}/bids` | ใช่ | **ไม่** | ยิงบิดได้ด้วย Bearer |
| `POST /accounts/on` / `/off` | ใช่ | **ไม่** | ใช้งานได้ด้วย Bearer |
| `POST /auth/signup` | – | **ไม่** (แต่ต้องมี authCode/OTP 6 หลัก) | `400` validate field ไม่ใช่ `403` |

**สรุปเทคนิค bypass:** ด่าน App Check ถูกติดไว้ *เฉพาะ* `/auth/signin`
→ ไม่ต้องปลอม Play Integrity/Firebase App Check เลย ขอแค่ **Bearer token ของบัญชีจริง** 1 ตัว
(ดักจาก traffic ของแอปจริง หรือล็อกอินในแอปจริงแล้วอ่าน token) แล้วเอามาใช้กับ
`/accounts/*`, `/transports*`, `/bids` ได้ทันทีเหมือนแอปเดิม — ซึ่งเป็นวิธีเดียวกับที่บอทเก่าทำ
(`AppTokenReader` อ่านค่า `intercepted_app_token` จาก prefs `koko_bot_prefs`)

ในแอปนี้: การ์ด **"API จริง (เหมือนแอพเดิม)"** → วาง Bearer token → กด "ตรวจ token + ดูงาน"
จะยิง `GET /accounts/profile` และ `GET /transports` จริง แล้วโชว์ชื่อคนขับ/งานแรก
สถานะ token ถูกบันทึกใน `Cfg.heroToken` และแสดงใน `/status` (`heroTokenSet`, `heroName`)

> หมายเหตุ: `X-Firebase-AppCheck` เป็น header ที่ถูกตรวจจริง (ยืนยันโดยการ bisect header)
> และเซิร์ฟเวอร์ไม่ได้ตรวจ User-Agent / ลายเซ็น request / rate limit ใด ๆ
