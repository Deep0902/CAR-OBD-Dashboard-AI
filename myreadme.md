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
dashboard.html               the dashboard UI (one file, vanilla JS/CSS)
static/                      images and icons the UI uses (car photo, nav icons), served at /static/
fonts/                       Outfit font, served at /fonts/Outfit.ttf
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

Every build keeps a copy in `releases\KushaqOBD-v<version>.apk` (never overwritten; a rebuild of
the same version gets a time stamp). **Bump `versionCode` and `versionName`** in
`android/app/build.gradle.kts` for each new release. APKs are git-ignored.

Copy the newest one from `releases\` to the phone and tap it to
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

The screen is laid out like the Figma "Final Draft" (v1.8). The top bar shows the car name and the
connection status; **Theme** and **Refresh connection** are at the top of **My Car** (v1.9). A floating bar at the bottom switches between
four sections, each with its own sub-tabs:

| Bottom bar | Sub-tabs |
| --- | --- |
| **Home** | Live Readings, Health Check (the vehicle card with odometer and fuel sits on top) |
| **Trips** | Mileage & Trip (Start trip, Manual/Automatic tracking), Past Trips (List or Calendar) |
| **Experimental** | Hidden Data, Under the Hood |
| **My Car** | car details and settings, fuel & odometer, car profile, data export |

Numbers roll smoothly to each new value (count-up). Phones that ask for reduced motion get plain
updates.

**My Car**: car settings (name, variant, fuel price, currency, car profile), fuel & odometer, and
export of all data (ZIP) or the current drive (CSV). **Past Trips**: export all trips (CSV, one
row per trip), import trips (CSV), a summary of all trips, and a calendar whose monthly summary
changes as you page through months; tap a trip to see its details (and export it second by
second). On the phone each export opens Android's **Save as** screen.

### Fuel left and odometer

The Kushaq doesn't report its fuel gauge or its odometer over standard OBD. So in **My Car →
Fuel & odometer** you enter the litres in the tank (or tap **Tank is full**) and the odometer from
the instrument cluster once. From then on the engine counts the fuel down using its fuel estimate
and counts the kilometres up from the car's speed. Both are saved to `logs/<car>/gauges.json` every
30 s, so when the car is off the app and Android Auto show the **last known** values. **Tank is
full now** in the fill-up calibration also sets the fuel to a full 50 L tank. If a car does report
fuel level (PID 01 2F) or odometer (PID 01 A6), those readings are used instead. Home shows
`30/50 L`; Android Auto has a **Fuel** tile (first on the Dashboard) with the same value and a
10-segment level bar.

## 6. Android Auto

Android Auto treats apps installed from an APK differently from Play Store apps, so the app has
two car screens. Both show the same eight tiles: **Speed**, **Engine** (rpm), **Engine temp**,
**Battery**, **Mileage** (now), **Distance** and **Engine time** (both for the current trip; "—"
when no trip is running) and **Trip** (fuel cost, or "Not started"). The bar under each value is green
when normal, amber for warming up / low battery / high rpm, red for hot / very low. When the car
isn't connected, the Speed tile shows the status instead ("Car is off", "Connecting…").

| Car screen | Files | Shows up when |
|---|---|---|
| **Full-screen dashboard**: tile grid, **Start trip / End trip** button and a **Past trips** (clock) button at the top right; tap a tile for details | `CarDashScreen.java` | Android Auto accepts the app as installed **from Google Play** (Play internal testing, or a tool that marks the install as from Play) |
| **Media-style browse screen**: tabs **Dashboard** and **Past trips**; tap a tile for details; Start / End trip is the first line under the **Trip** tile | `ObdMediaService.java` | Installed from an APK **and** Android Auto's **Unknown sources** is on |

The media screen never registers as "playing", so there is no Play button, no Now Playing screen
and no media card in the split view. Tiles are redrawn only when their own value changes, which
stops the screen from flickering. Tiles are pictures drawn by `CarArt.java` (served to Android
Auto by `CarArtProvider.java`); `CarTiles.java` decides what each tile shows; `ObdApi.java` talks
to the app's engine.

**Turn on Unknown sources (once):**
1. Phone: Settings → Apps → Android Auto → **Additional settings in the app** (or open Android Auto).
2. Scroll down, tap **Version** about 10 times, accept → developer mode.
3. ⋮ menu (top right) → **Developer settings** → tick **Unknown sources**.
4. Force-stop Android Auto (or reboot), then connect to the car.
5. Car screen → app launcher (grid icon) → **Kushaq OBD**. If it's missing, use
   **Customise launcher** in Android Auto settings on the phone and enable it.

The phone app must be able to reach the OBD adapter as usual; the car screens show its data.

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

## Font

The app uses **Outfit** (SIL Open Font License, `fonts/OFL.txt`). The phone UI loads
`fonts/Outfit.ttf` (served by the engine at `/fonts/Outfit.ttf`); the Android Auto tiles are drawn
with `android/app/src/main/res/font/outfit.ttf`. Keep the two copies the same. Text Android Auto
draws itself (titles under tiles, lists, buttons) always uses the car screen's own font.

## Trips: manual or automatic

Phone app → **Mileage & trip** → **Trip tracking** (saved in `logs/app_settings.json`).

- **Manual**: Start trip / End trip by hand (the old behaviour, and the default).
- **Automatic**: a trip starts when the engine is running (400–8000 rpm) **and** the car is moving
  (5–250 km/h) continuously for 5 s with at least 3 readings. Idling while parked, a car rolling with
  the engine off, and one-off glitches don't start a trip. The start time is back-dated to when
  the car began moving, and the distance/time of those 5 s is kept. It ends when the engine has stopped for:
  2 min if the car stopped answering (ignition off), 5 min if the adapter is still connected,
  10 min if Bluetooth was lost. The end time is when the engine stopped. A restart within that
  window continues the same trip, so traffic lights, short stops and Bluetooth drops don't split it.
- The car's ignition isn't readable over OBD, so engine speed and road speed are the signals. Not measured:
  distance driven while Bluetooth is down.
- Automatic mode needs the app running in the background: keep its notification, allow background
  running (the card has a button), and the app restarts itself after a phone reboot (`BootReceiver`).
- A running trip is saved every 30 s (`trip_active.json`), so closing the app or a reboot doesn't
  lose it. In automatic mode, a trip that was left running is ended at its real end time.
- Switching modes never touches a running trip. It carries on, and then ends by itself (automatic)
  or when you press End trip (manual).

All of this lives in `obd_dashboard.py` (`trip_watch`, `Trip.checkpoint` / `resume`).

## Importing trips (CSV)

**Past trips → Import trips (CSV)** reads the file that **Export all trips (CSV)** writes. Columns
are matched by name; only `Started` and `Distance (km)` are required. Exports now also include
`Engine running (s)`; for older files it's worked out as idling + moving. Trips you already have
(same trip id or same start time) are skipped. Existing trips are never changed, and bad rows are
skipped and listed. Imported trips are marked "Imported" and have no second-by-second charts
(`trips.import_csv`).

## Android Auto: Past trips and app bar

- **Past trips** shows one card per trip in the dashboard tile style: `WEDNESDAY | 09 DEC`, distance,
  `1:39 PM – 1:52 PM` and `Engine 12 min`. A running trip comes first with `– Ongoing`. Tap a
  card for all its numbers.
- **App bar shortcut**: not available for the APK install. v1.6 tried registering as a (stopped)
  media source while Android Auto is connected. The shortcut still didn't appear, and Android Auto
  then opened the app on its player screen instead of the Dashboard, so v1.7 removed it. The media
  session is never active, so the app always opens on its Dashboard tab. The full-screen template
  app (`CarDashScreen`, shown for Play installs) opens directly on the Dashboard too.
  Workaround: Android Auto settings on the phone → **Customise launcher** → move Kushaq OBD to the top.


## v1.12

- **Engine off:** once the car stops answering (ignition off, link lost) or a reading is more than 15 s
  old, engine speed, road speed, engine load and airflow read **0** in the app and on Android Auto
  instead of the last value. Temperatures and battery keep their last reading.
- **Android Auto tile order:** Speed, Mileage, Distance, Engine rpm, then Fuel, Engine temp, Battery,
  Engine time, Trip.
- **Trip details:** a *Where the time went* bar shows driving vs idling time.
- **Experimental:** *Under the Hood* is now the first sub-tab and opens by default; *Hidden Data* second.
- **Home-screen widgets** (phone only; long-press the home screen → Widgets → Kushaq OBD):
  - **Trip status** (4×1): whether a trip is running, its time, distance and mileage, and an **End
    trip** button. Without a trip it says so (and whether trips start by themselves).
  - **Car info** (4×2): odometer, fuel left with a level bar, and average mileage over all saved
    trips, plus the connection state.
  - The app's service redraws them every few seconds while it runs; when the app is stopped they keep
    the last values and show *App closed*. Tapping a widget opens the app.

## v1.13

- **Trips screen:** three tabs, *Trips* (tracking mode, this trip's distance/time/cost, where the time
  went), *Mileage* (trip average, mileage now, fuel burn, fill-up calibration) and *Past Trips*. The
  **Start trip / End trip** button sits above the tabs, full width.
- **All trips summary:** Total Distance, Average Mileage, Fuel Used and Total Cost in a 2 × 2 grid.
- **Light theme is the default.** The Theme button in My Car still switches to dark and remembers it.
  The widgets use the light theme too.
- **Car info widget:** a 2 × 2 grid of stat boxes (Odometer, Fuel with level bar, Avg mileage,
  Range left ≈ fuel × average mileage) that fills the widget; it can be resized smaller.
- **Android Auto dashboard (My Car):** switch each tile on or off and move it up or down. Saved in
  the app's settings (`aa_tiles`); the car screen picks it up within a few seconds. At least one tile
  stays on; *Reset to default* restores Speed, Mileage, Distance, Engine rpm, Fuel, Engine temp,
  Battery, Engine time, Trip.

## v1.14

- **Trips screen back to two tabs:** *Past Trips* (first, opens by default) and *Mileage*, which has
  Trip tracking at the top, then the trip average, mileage and trip stats, where the time went and
  the fill-up calibration. Start trip / End trip stays full width above the tabs.
- **Car info widget fixed:** it showed "Can't load widget" because its layout used a `Space` view,
  which home-screen widgets don't allow. Gaps are now margins.

## v1.15

- **Your data (My Car):** *Export all data* (ZIP) now also contains the chosen car (`active.txt`) and a
  `kushaq-export.json` manifest with the fuel level, odometer and settings at export time. Fuel and
  odometer are written to disk just before exporting, so the ZIP is never up to 30 s stale.
- **Import data (ZIP)** replaces *This drive (CSV)*: restores a backup made with Export all data. Files
  in the backup replace the same files here (settings, Android Auto tiles, fuel & odometer, car
  profile, last trip); trips that exist only on this phone are kept. The app takes the restored data
  into use at once and reloads. Refused while a trip is running, for files that aren't such a backup,
  and for any path outside the data folders.
- **Experimental:** a warning shows every time the section is opened (*Go back* / *I understand*).
- **Fuel level and odometer from the car:** during a trip, hidden-data decoding reads only engine
  values, so fuel level (PID 2F) and odometer (PID A6) were not read for up to an hour. They are now
  read every 20 s in that mode too, which also fills them in on a fresh install as soon as the car
  reports them.
