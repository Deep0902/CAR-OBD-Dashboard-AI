# My setup: running the dashboard on laptop and phone

My fork: <https://github.com/Deep0902/CAR-OBD-Dashboard-AI>
Original project: <https://github.com/navyansh1/CAR-OBD-Dashboard-AI>

The project was built for macOS. On **Windows** and **Android** it runs in
**replay** mode (plays back real recorded drives) or **demo** mode (fake data) without a
car. On the **laptop** it also connects to my **Skoda Kushaq 1.0 TSI** over Bluetooth
(see **1b**). Connecting to the car from the phone is a later step (see the end).

| | Laptop (Windows) | Phone (OnePlus 5, Termux) |
|---|---|---|
| Project folder | `D:\Code\GitHub\CAR-OBD-Dashboard-AI` | Internal storage › `Github` › `CAR-OBD-Dashboard-AI` |
| Same folder in a terminal | — | `/sdcard/Github/CAR-OBD-Dashboard-AI` |
| Dashboard address | <http://127.0.0.1:8327> | <http://127.0.0.1:8327> (in the phone's Chrome) |

---

## 1. Laptop (Windows)

All commands are for **PowerShell**, run from `D:\Code\GitHub\CAR-OBD-Dashboard-AI`.

### One-time setup

1. Create a virtual environment:

   ```powershell
   python -m venv .venv
   ```

2. Install the packages.
   **Don't** run `pip install -r requirements.txt` on Windows. It includes
   `pyobjc-framework-IOBluetooth`, which only exists on macOS, and that makes the
   **whole** install fail. Install only the packages the dashboard needs:

   ```powershell
   .venv\Scripts\python.exe -m pip install obd==0.7.3 pyserial==3.5 numpy
   ```

   ```powershell
   venv\Scripts\activate.bat
   ```

### Run it

1. Start the dashboard:

   ```powershell
   .venv\Scripts\python.exe -u obd_dashboard.py --replay
   ```

2. Open <http://127.0.0.1:8327> in your browser.
3. Stop it: press **Ctrl + C** in that PowerShell window.

> `--replay` plays the **recorded sample drives** that come with the project (Hyundai Creta and
> Suzuki Swift), so it always shows those cars. That's only a demo. For **your Kushaq**, use the
> live steps in **1b** below. Replay no longer changes which car the live dashboard opens with.

---

## 1b. Laptop + car: live data from the Skoda Kushaq

Adapter: ELM327 v1.5 Bluetooth, named **OBDII** (address `00:10:CC:4F:36:03`).
Car: Skoda Kushaq 1.0 TSI manual (engine computer reports calibration `04C…`, CAN 11-bit 500k).

### One-time setup

1. Pair the adapter: plug it into the OBD port, turn the ignition on, then
   **Windows Settings › Bluetooth & devices › Add device › Bluetooth › OBDII**
   (PIN, if asked: `1234`, or `0000`).
2. The car profile `cars/kushaq.json` is in the repo. The dashboard picks it automatically
   from the engine's calibration number.

### Every time

You need **two PowerShell windows**, both in `D:\Code\GitHub\CAR-OBD-Dashboard-AI`.

1. **Start the car** (or at least ignition ON). The adapter needs power from the OBD port.

2. **Window 1: start the Bluetooth bridge** and leave it running:

   ```powershell
   .venv\Scripts\python.exe -u bt_bridge_win.py
   ```

   Wait for a line like `link up: 00:10:CC:4F:36:03 -> 'ELM327 v1.5'`.
   The first try often says `timed out`. That's normal; it keeps retrying by itself.

3. **Window 2: start the dashboard** on the bridge:

   ```powershell
   .venv\Scripts\python.exe -u obd_dashboard.py --port socket://127.0.0.1:35000
   ```

4. Open <http://127.0.0.1:8327>. The first connection takes about 10–20 seconds (it reads the
   car's identity, trouble codes and self-tests first), then the gauges go live.

5. **Stop:** Ctrl + C in window 2 (dashboard), then in window 1 (bridge).

### Why a bridge and not COM5?

Windows creates a "Standard Serial over Bluetooth link" port (**COM5** for this adapter), but
it's unreliable with cheap ELM327 adapters: opening it fails with *"The system cannot find
the file specified"*. `bt_bridge_win.py` talks to the adapter over Bluetooth directly instead,
keeps the link alive and reconnects by itself, and hands the data to the dashboard on
`127.0.0.1:35000`.

Windows Settings showing the adapter as **"Paired"** rather than **"Connected"** is normal. It only
connects while a program (the bridge) is using it.

### What was changed to make this car work

| Problem on this car / Windows | Fix |
|---|---|
| Adapter drops the Bluetooth link after ~10 s of silence (the "keeps disconnecting" problem) | The bridge sends a harmless adapter-only voltage check (`ATRV`) every 3 s while idle |
| The adapter hangs when asked for 4+ readings in one request, and misses ~40% of the smaller batched replies | `"multi_pid": false` in `cars/kushaq.json`: one reading per request (still 1–2 updates a second). `"multi_pid_max_bytes": 7` limits batch size if batching is ever turned back on |
| Another device on the car's network (probably a telematics unit) makes the engine send extra replies. These could be shown as the wrong reading, and when one arrived together with ours, the OBD library threw both away (~35% of requests failed) | The dashboard ignores replies that don't match what it asked for, and splits mixed answers apart to recover its own reply. Failures went from ~35% to ~2% |
| An occasional empty answer to "which readings do you support?" left the dashboard with no live data | That question is retried |
| The Hyundai module scan would probe Hyundai addresses (incl. ABS/airbag) on a Skoda | Skoda profile scans the engine computer only, read-only |
| Windows text-encoding issues (`Â·` in the title; the CSV log crashed on `λ`, which restarted the session) | All files read/written as UTF-8 |
| A Windows file-locking race made the dashboard think the Bluetooth link had dropped | It retries reading the bridge's status file before giving up |
| Running `--replay` permanently switched the saved car to the Hyundai Creta, so the live dashboard opened as a Creta | Replay keeps its own car choice. `"default": true` in `cars/kushaq.json` makes the Kushaq the default, even on a fresh clone |

### Fuel price, and how fuel use is calculated

**Where to change the values:** `cars/kushaq.json` (open it in VS Code). Restart the dashboard
afterwards (Ctrl + C in window 2, then start it again); the bridge can keep running.

| Setting | Current | What it does |
|---|---|---|
| `"fuel_price"` | `111.0` | Petrol price per litre, used for trip cost and "money spent idling" |
| `"currency"` | `"₹"` | Symbol shown before prices |
| `"displacement_l"` | `0.999` | Engine size in litres (1.0 TSI = 999 cc). Used in the fuel estimate |
| `"volumetric_efficiency"` | `0.85` | How well the engine "breathes" (starting guess). **Fill-up calibration adjusts this for you**, so you normally never edit it by hand |
| `"fuel_tank"` | `"50 litres"` | Shown on the My car page only |

The dashboard shows the price it is using under **Mileage & trip** ("petrol at ₹111/L").

**How fuel is estimated:** the Kushaq doesn't report fuel use or airflow (no MAF sensor) over
OBD, so the dashboard estimates it the way the engine computer itself does
("speed-density"):

1. From **manifold pressure** (MAP), **intake air temperature**, **RPM** and **engine size**, it
   works out how much air the engine pulls in each second (gas law × `volumetric_efficiency`).
2. Petrol burns at **14.7 g of air per 1 g of fuel**, so fuel = air ÷ 14.7.
3. Grams → litres using petrol density (0.745 kg/L). Example at idle: about **0.8 L/h**.
4. Integrated over time → litres used; × `fuel_price` → **trip cost**; distance ÷ litres → **km/L**.

It's an estimate, typically within 10–15% before calibration. To make it exact for this car:

**Fill-up calibration** (Mileage & trip → *Make mileage exact with a fill-up*):
1. Fill the tank to **full**, then click **Tank is full now**.
2. Drive normally, **always with the dashboard running** (or the comparison is off).
3. At the next fill-up, fill to full again, type the **litres shown on the pump**, click
   **Calibrate**. The dashboard compares its estimate with the real litres and corrects
   `volumetric_efficiency` in `cars/kushaq.json` itself. Each fill-up makes it more accurate.

Very short trips with lots of idling (like a first test) show low km/L. That's expected.

### Troubleshooting (car)

- **Bridge keeps saying `timed out`:** is the ignition on? Is the phone or another app
  connected to OBDII? The adapter accepts only one connection. Turn off Bluetooth on the phone
  and try again.
- **Dashboard says "Waiting for Bluetooth":** the bridge isn't running or has no link yet.
  Check window 1.
- **Dashboard says "Parked":** the engine is off (battery below 13.2 V). It stays quiet so the car
  can sleep, and reconnects by itself when you start the engine.
- **Dashboard stuck with no live readings:** stop it (Ctrl + C) and start it again. Leave the
  bridge running.

---

## 2. Phone (Android, Termux)

The dashboard runs **on the phone itself** inside the **Termux** app, and you view it in
the phone's Chrome. No laptop needed.

### Run it

1. Open **Termux** and type:

   ```bash
   cd /sdcard/Github/CAR-OBD-Dashboard-AI
   python obd_dashboard.py --replay
   ```

2. Open **Chrome** on the phone and go to <http://127.0.0.1:8327>
3. Stop it: go back to Termux and press **CTRL + C** (CTRL is on the extra-keys row above
   the keyboard). Or, from any Termux window:

   ```bash
   pkill -f obd_dashboard
   ```

### Keep it running while you're in Chrome

Android may close Termux in the background. To prevent that:
- Pull down the notifications, find **Termux** and tap **Acquire wakelock**
  (or type `termux-wake-lock` in Termux).
- **Settings › Apps › Termux › Battery** → **Unrestricted / Don't optimize**.

### One-time setup (already done on this phone; for reference / a new phone)

1. Install **Termux** (Google Play or F-Droid) and open it once.
2. Give Termux **All files access**, so it can use internal storage:
   **Settings › Apps › Special app access › All files access › Termux › Allow**.
   The ordinary "Files and media" permission is **not** enough for this Termux version.
3. In Termux, install the tools and packages:

   ```bash
   pkg update
   pkg install git python python-numpy
   pip install obd==0.7.3 pyserial==3.5
   ```

   Install numpy with `pkg`, not pip; pip would try to compile it on the phone.

4. Create a folder named `Github` in internal storage (with any file manager), then clone:

   ```bash
   cd /sdcard/Github
   git clone https://github.com/Deep0902/CAR-OBD-Dashboard-AI.git
   ```

5. Git won't use a repo in shared storage until you tell it to trust the folder, and it
   needs to ignore file permissions there (Android doesn't keep them):

   ```bash
   git config --global --add safe.directory /storage/emulated/0/Github/CAR-OBD-Dashboard-AI
   cd /sdcard/Github/CAR-OBD-Dashboard-AI
   git config core.fileMode false
   ```

---

## 3. Making changes: laptop → GitHub → phone

1. **On the laptop:** edit the code, then commit and push to your fork:

   ```powershell
   git add .
   git commit -m "Describe the change"
   git push
   ```

2. **On the phone, in Termux:** stop the dashboard if it's running (CTRL + C), then pull:

   ```bash
   cd /sdcard/Github/CAR-OBD-Dashboard-AI
   git pull
   ```

3. Start the dashboard again (see **Run it** above).

Make changes on the laptop and only **pull** on the phone. Pulling from a public repo
needs no login. Pushing from the phone would need a GitHub token set up in Termux.

### Getting updates from the original project (optional)

The laptop repo has the original project as `upstream`:

```powershell
git fetch upstream
git merge upstream/main
git push
```

Then `git pull` on the phone as usual.

---

## 4. Troubleshooting

### Laptop
- **`No module named 'obd'`**: the packages aren't in the venv. Run the install command
  from the laptop one-time setup.
- **Port already in use**: an old copy is still running. Close its PowerShell window, then
  start again.

### Phone
- **`detected dubious ownership in repository`**: run the `safe.directory` command from
  phone setup step 5.
- **`Operation not permitted` / `Permission denied` in `/sdcard`**: Termux lost
  **All files access**. Turn it back on (phone setup step 2).
- **`ls` shows `???` or "Function not implemented"**: the OnePlus 5's old Linux kernel
  (4.4) doesn't support a call that newer Termux tools use. Your files are fine. Use a file
  manager, or list a folder with:

  ```bash
  python -c "import os; print(os.listdir('.'))"
  ```

- **Port already in use**: run `pkill -f obd_dashboard`, then start again.
- **`git pull` says local changes would be overwritten**: you edited files on the phone.
  To throw those phone edits away and match GitHub:

  ```bash
  git checkout -- .
  git pull
  ```

The dashboard writes its trips and data to `logs/` inside the project folder. Git ignores
that folder, so it never blocks a pull.

---

## 5. Optional: controlling the phone from the laptop over USB

Handy for copying files or running commands on the phone from the laptop's keyboard.
Needs USB debugging on, and the laptop key `C:\Users\deept\.ssh\termux_phone` (already
authorized in Termux).

1. In Termux on the phone, start the SSH server (needed again after every phone restart):

   ```bash
   sshd
   ```

2. On the laptop (Git Bash), forward the port over USB and connect:

   ```bash
   adb forward tcp:8022 tcp:8022
   ssh -i ~/.ssh/termux_phone -p 8022 u0_a194@127.0.0.1
   ```

If `adb devices` shows nothing: unlock the phone, re-plug the cable, accept the
**Allow USB debugging** popup, and wait a few seconds before trying again.

To turn the SSH server off: `pkill sshd` in Termux.

---

## 6. Phone app: "Kushaq OBD" (Android)

A real Android app in the `android/` folder. It does on the phone what the laptop does with two
windows: a Bluetooth bridge to the OBDII adapter, plus the same Python dashboard (embedded with
Chaquopy), shown full screen. No Termux needed.

What's inside:

| Part | File | Does |
|---|---|---|
| Bluetooth bridge | `android/app/src/main/java/com/carobd/kushaq/BluetoothBridge.java` | Java copy of `bt_bridge_win.py`: connects to the paired `OBDII`, keep-alive, reconnects, serves `127.0.0.1:35000` |
| Background service | `ObdService.java` | Keeps the bridge + dashboard running with the screen off; notification with **Stop** |
| Screen | `MainActivity.java` | Asks for permissions, shows `http://127.0.0.1:8327` |
| Python start | `android/app/src/main/python/android_boot.py` | Runs `obd_dashboard.py --port socket://127.0.0.1:35000` |

The dashboard `.py` files, `dashboard.html` and `cars/*.json` are copied from the repo root into
the app on every build, so edits to the dashboard are picked up by rebuilding.

### Use it in the car

1. Phone Bluetooth settings: pair **OBDII** (PIN `1234`) once.
2. Ignition on (engine on for live data).
3. Open **Kushaq OBD**. First launch: allow **Nearby devices** and **Notifications**.
   First start takes ~30 s (unpacks Python).
4. Close it: notification → **Stop**. (Back button only hides it; it keeps logging the trip.)

Trips, CSVs and logs on the phone: `Android/data/com.carobd.kushaq/files/logs/`.
If the dashboard fails to start, the error is in `.../files/logs/app_error.txt`.

### Build and install (laptop, phone on USB)

One-time tools (already installed on this laptop): JDK 23, Android SDK at `C:\Android\sdk`,
Gradle at `C:\Android\gradle-8.11.1`, Python 3.12 (`py -3.12`).

```powershell
cd D:\Code\GitHub\CAR-OBD-Dashboard-AI\android
$env:JAVA_HOME = "C:\Program Files\Java\jdk-23"
C:\Android\gradle-8.11.1\bin\gradle.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Phone logs while testing: `adb logcat -s ObdBridge ObdService python.stdout python.stderr`
