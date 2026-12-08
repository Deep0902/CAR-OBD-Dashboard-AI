# Kushaq OBD: developer guide

Everything needed to change, build and install the Android app.

## 1. Project layout

```
android/                     Android Studio / Gradle project
  app/build.gradle.kts       app config, Python packages, copyDashboard task
  app/src/main/java/...      BluetoothBridge, ObdService, MainActivity, CarDash* (Android Auto)
  app/src/main/python/       android_boot.py: starts the engine inside the app
  app/src/main/res/          icon, strings, Android Auto descriptor (xml/)
obd_dashboard.py             OBD engine + local web API (127.0.0.1:8327)
cars.py, cars/kushaq.json    car profile (fuel price, variants, engine size, adapter tuning)
trips.py                     trip history + CSV exports
re_learn.py, hyundai.py      hidden-data decoder, manufacturer module scan (Skoda: engine only)
dashboard.html               the dashboard UI
```

On the phone, everything the app records lives in
`Android/data/com.carobd.kushaq/files/` (`logs/` = trips, drive CSVs, calibration; `cars/` = your
saved car settings). If the engine fails to start, the error is in `files/logs/app_error.txt`.

## 2. One-time tools (already installed on this laptop)

| Tool | Where |
|---|---|
| JDK 23 | `C:\Program Files\Java\jdk-23` |
| Android SDK (platform 34, build-tools 34) | `C:\Android\sdk` (set in `android/local.properties`, git-ignored) |
| Gradle 8.11.1 | `C:\Android\gradle-8.11.1` |
| Python 3.12 (Chaquopy needs it at build time) | `py -3.12` |

Android Studio also works: open the `android/` folder.

## 3. Build the APK

```powershell
cd D:\Code\GitHub\CAR-OBD-Dashboard-AI\android
$env:JAVA_HOME = "C:\Program Files\Java\jdk-23"
C:\Android\gradle-8.11.1\bin\gradle.bat assembleDebug
```

The APK is `android\app\build\outputs\apk\debug\app-debug.apk`. Copy it to the phone and tap it to
install (allow "Install unknown apps" for your file manager), or with USB debugging:

```powershell
C:\Android\sdk\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

Phone logs while testing: `adb logcat -s ObdBridge ObdService python.stdout python.stderr`

## 4. Work on the dashboard UI without a phone

The engine runs on a laptop too, with fake data, which is the quickest way to change `dashboard.html`:

```powershell
cd D:\Code\GitHub\CAR-OBD-Dashboard-AI
python -m venv .venv
.venv\Scripts\pip install obd==0.7.3 pyserial==3.5 numpy
.venv\Scripts\python obd_dashboard.py --demo
```

Open http://localhost:8327 and use the browser's device toolbar to check phone / tablet sizes.
Rebuild the APK afterwards to ship the change.

## 5. Using the app

1. Pair the OBD adapter in the phone's Bluetooth settings once (PIN is usually `1234`). The app
   finds it by itself (any paired device that looks like an OBD adapter; the one that worked
   last time wins).
2. Ignition on, open **Kushaq OBD**, allow **Nearby devices** and **Notifications**.
3. **Refresh** (↻, top bar): restarts the Bluetooth link and the car connection, then reloads.
4. If the adapter can't be reached for 45 s, a full-screen message lists what to check
   (adapter seated, ignition, Bluetooth, other OBD apps, faulty port/adapter).
5. Close the app with **Stop** in its notification (Back only hides it; trips keep recording).

**My car** tab: car settings (name, variant, fuel price, currency) and export of all data (ZIP)
or the current drive (CSV). **Past trips** tab: export all trips (CSV, one row per trip) or one
trip second by second. On the phone each export opens Android's **Save as** screen.

## 6. Android Auto

The app adds a "Kushaq OBD" screen to Android Auto with speed, rpm, engine temperature, battery,
mileage and trip cost (refreshed every 2 s). Android Auto only allows Google's templates, so this
is a compact text view; the full dashboard stays on the phone.

Android Auto hides apps that aren't installed from the Play Store. To see it:
1. Android Auto settings → tap **Version** 10 times → **Developer settings** (⋮ menu).
2. Turn on **Unknown sources**.
3. Reconnect to the car. The app appears in the Android Auto launcher.

The phone app must be able to reach the adapter as usual; the car screen just shows its data.

## 7. Fuel price and how fuel use is estimated

Change the price, currency, name or variant in the app: **My car → Car settings**. The variant
also sets the engine size used for fuel (1.0 TSI = 0.999 L, 1.5 TSI = 1.498 L).

The Kushaq doesn't report fuel use or airflow over OBD, so the engine estimates it
("speed-density"): air per second from manifold pressure, intake temperature, rpm and engine size
(× `volumetric_efficiency`), fuel = air ÷ 14.7, grams → litres at 0.745 kg/L, × price = cost.
It's typically within 10–15% before calibration.

**Fill-up calibration** (Mileage & trip → *Make mileage exact with a fill-up*): fill to full, tap
**Tank is full now**, drive with the app running, fill to full again and enter the litres from the
pump. The app corrects `volumetric_efficiency` itself; each fill-up makes it more accurate.

## 8. What was tuned for this car

| Problem | Fix |
|---|---|
| Adapter drops the Bluetooth link after ~10 s of silence | Bridge sends an adapter-only `ATRV` every 3 s while idle |
| Adapter hangs on multi-reading requests | `"multi_pid": false` in `cars/kushaq.json` (one reading per request) |
| Extra replies from another module on the car's network made ~35% of requests fail | Replies that don't match the request are ignored, mixed answers are split; failures ~2% |
| Occasional empty "supported readings" answer | Retried |
| Module scan probed Hyundai addresses | Skoda profile scans the engine computer only, read-only |

## 9. Troubleshooting

- **"Connecting to OBD adapter…" forever:** Bluetooth on? Adapter paired? Ignition on? Another app
  (Car Scanner) connected to it? Tap Refresh.
- **"Car is off":** engine off; the app checks only the battery voltage every 15 s so the car can
  sleep, and reconnects when you start the engine.
- **Dashboard never loads:** look at `files/logs/app_error.txt` (path in section 1).
- **Build error about Python:** Chaquopy needs Python 3.12 on the laptop (`py -3.12 --version`).
