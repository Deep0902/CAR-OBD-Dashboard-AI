# Kushaq OBD (Android)

An Android app that reads live data from a Skoda Kushaq (1.0 / 1.5 TSI) through a cheap ELM327
Bluetooth OBD adapter: live gauges, health check, mileage and trip cost, past trips, data export,
and a compact screen for Android Auto.

**Android 8+ (arm64)** · **any ELM327 Bluetooth Classic adapter** · **read-only: never writes to the car**

## How it works

| Part | Where | Does |
|---|---|---|
| Bluetooth link | `android/app/src/main/java/com/carobd/kushaq/BluetoothBridge.java` | Connects to the paired OBD adapter, keeps the link alive, reconnects, serves it on `127.0.0.1:35000` |
| Background service | `ObdService.java` | Keeps the link and the engine running with the screen off; notification with **Stop** |
| Phone screen | `MainActivity.java` | Full-screen dashboard, permissions, "Save as" for exports, Refresh hook |
| Android Auto screen | `CarDashService.java`, `CarDashScreen.java` | Live readings on the car display (Google's car templates) |
| OBD engine | `obd_dashboard.py`, `cars.py`, `trips.py`, `re_learn.py`, `hyundai.py` (repo root) | Talks ELM327, decodes readings, trips, fuel estimate, local web API on `127.0.0.1:8327`; runs inside the app via [Chaquopy](https://chaquo.com/chaquopy/) |
| Dashboard screen | `dashboard.html` (repo root) | The whole UI (no build step) |
| Car profile | `cars/kushaq.json` | Engine size, fuel price, variants, adapter tuning |

The root files are copied into the app on every build (`copyDashboard` in `android/app/build.gradle.kts`).

## Build

See **[myreadme.md](myreadme.md)** for the full developer guide (tools, build, install, testing the
UI on a laptop, Android Auto, troubleshooting).

## Credits

Based on [CAR OBD Dashboard AI](https://github.com/navyansh1/CAR-OBD-Dashboard-AI) by **Navyansh Kothari**
([navygeeks.in](https://www.navygeeks.in)), which reads cars from a Mac. This branch turns it into an
Android app for the Skoda Kushaq.

- [python-OBD](https://github.com/brendan-w/python-OBD) for the OBD-II command set.

## License

[MIT](LICENSE).

<sub>Use at your own risk. Don't look at the phone while driving.</sub>
