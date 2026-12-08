"""Starts the OBD dashboard inside the Android app.

The app (ObdService) unpacks the dashboard's files to `app_dir` and calls run(). Everything the
dashboard writes (trips, logs, chosen car, calibrated profile) goes to `data_dir`, which survives
app updates. The Bluetooth link is handled by the app's Java BluetoothBridge, which serves the
adapter on 127.0.0.1:35000 and writes logs/bridge_status.json exactly like bt_bridge.py does.
"""
import os
import sys


def run(app_dir, data_dir):
    os.environ["OBD_DATA_DIR"] = data_dir
    os.makedirs(os.path.join(data_dir, "logs"), exist_ok=True)
    if app_dir not in sys.path:
        sys.path.insert(0, app_dir)
    os.chdir(app_dir)
    import obd_dashboard
    sys.argv = ["obd_dashboard.py", "--port", "socket://127.0.0.1:35000"]
    obd_dashboard.main()          # serves http://127.0.0.1:8327 until the app is stopped
