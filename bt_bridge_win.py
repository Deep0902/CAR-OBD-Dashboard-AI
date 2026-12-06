"""
ELM327 Bluetooth -> TCP bridge for Windows (the Windows twin of bt_bridge.py).

Why this exists
  Windows gives a paired ELM327 a "Standard Serial over Bluetooth link (COMx)" port,
  but with cheap adapters that port is unreliable: opening it fails with
  "The system cannot find the file specified", or the link drops and never recovers.
  Windows Settings also shows the adapter flipping between connected and disconnected.

What it does
  * Talks to the adapter's RFCOMM channel directly with a Bluetooth socket
    (no COM-port driver involved). Python's standard library only.
  * Keeps that link open for as long as the bridge runs.
  * If the link closes, or the adapter stops answering, it reconnects on its own.
  * Serves the raw byte stream on 127.0.0.1:35000, so the dashboard (or any OBD
    software) can use it: obd_dashboard.py --port socket://127.0.0.1:35000
    Clients may connect and disconnect as often as they like.
  * Writes logs/bridge_status.json, which the dashboard reads to know the link is up.

Usage
  .venv\\Scripts\\python.exe -u bt_bridge_win.py                     # finds the paired adapter named OBDII
  set OBD_BT_ADDR=00:10:CC:4F:36:03 & python bt_bridge_win.py        # or give its address
"""
import json, os, queue, re, signal, socket, sys, threading, time, traceback

HERE = os.path.dirname(os.path.abspath(__file__))
CONF = {
    "address": os.environ.get("OBD_BT_ADDR", ""),      # e.g. 00:10:CC:4F:36:03; blank = find by name
    "name": os.environ.get("OBD_BT_NAME", "OBDII"),
    "channel": int(os.environ.get("OBD_BT_CHANNEL", "1")),
    "tcp_port": int(os.environ.get("OBD_TCP_PORT", "35000")),
}
STATUS_FILE = os.path.join(HERE, "logs", "bridge_status.json")
STALL_SECONDS = 6.0      # sent bytes, nothing back for this long -> link is stuck
# The adapter (or Windows) closes an idle Bluetooth link after ~10 s. When no client is using the
# link, ask the adapter for its battery voltage this often. ATRV is answered by the adapter itself
# and never goes onto the car's network, so the car's computers can still go to sleep.
KEEPALIVE_SECONDS = 3.0
os.makedirs(os.path.join(HERE, "logs"), exist_ok=True)


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def paired_devices():
    """{name: 'AA:BB:CC:DD:EE:FF'} for every Bluetooth device paired with this PC (from the registry)."""
    import winreg
    out = {}
    path = r"SYSTEM\CurrentControlSet\Services\BTHPORT\Parameters\Devices"
    try:
        root = winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, path)
    except OSError:
        return out
    i = 0
    while True:
        try:
            mac = winreg.EnumKey(root, i)
        except OSError:
            break
        i += 1
        try:
            with winreg.OpenKey(root, mac) as k:
                raw, _ = winreg.QueryValueEx(k, "Name")
            name = bytes(raw).split(b"\0")[0].decode(errors="replace")
            out[name] = ":".join(mac[j:j + 2] for j in range(0, 12, 2)).upper()
        except OSError:
            pass
    return out


class Bridge:
    def __init__(self):
        self.bt = None
        self.tx = queue.Queue()
        self.client = None
        self.client_lock = threading.Lock()
        self.bt_lock = threading.Lock()
        self.probe_buf = None          # when not None, rx goes here (link self-test)
        self.last_tx = 0.0
        self.last_activity = 0.0       # last byte sent or received, for the keep-alive
        self.pending = False           # bytes sent, waiting for any reply
        self.backoff = 1.0
        self.st = {
            "state": "starting", "device": CONF["name"], "address": None, "rfcomm_channel": None,
            "link_generation": 0, "reconnects": 0, "stalls": 0, "client": None,
            "bytes_tx": 0, "bytes_rx": 0, "last_error": None, "since": None,
            "pid": os.getpid(), "tcp_port": CONF["tcp_port"], "updated": time.time(),
            "platform": "windows",
        }
        self.write_status()

    # ---------- status ----------
    def write_status(self, **kw):
        self.st.update(kw)
        self.st["updated"] = time.time()
        tmp = STATUS_FILE + ".tmp"
        try:
            with open(tmp, "w") as f:
                json.dump(self.st, f)
            os.replace(tmp, STATUS_FILE)
        except OSError:
            pass      # the dashboard may be reading it right now; next write will land

    # ---------- bluetooth ----------
    def address(self):
        if CONF["address"]:
            return CONF["address"].replace("-", ":").upper()
        devs = paired_devices()
        if CONF["name"] in devs:
            return devs[CONF["name"]]
        raise RuntimeError(f"no paired Bluetooth device named {CONF['name']!r} "
                           f"(paired: {', '.join(devs) or 'none'}). Pair it in Windows Settings > Bluetooth.")

    def open_link(self):
        self.write_status(state="connecting")
        addr = self.address()
        self.write_status(address=addr)
        log(f"connecting to {CONF['name']} {addr} (RFCOMM channel {CONF['channel']}) ...")
        s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
        s.settimeout(15)
        try:
            s.connect((addr, CONF["channel"]))
        except OSError:
            s.close()
            raise
        s.settimeout(0.2)
        with self.bt_lock:
            self.bt = s
        threading.Thread(target=self.bt_reader, args=(s,), daemon=True).start()
        # self-test: the adapter must answer before we call the link "up".
        # Cheap adapters are often deaf for a moment right after the link opens, so give it
        # a few tries on the same link instead of dropping a good connection.
        time.sleep(0.5)
        reply = b""
        for attempt in range(4):
            reply = self.probe(b"ATI\r", 3.0)
            if b"ELM" in reply.upper():
                break
            time.sleep(0.5)
        else:
            self.close_link()
            raise RuntimeError(f"link opened but adapter did not answer ATI (got {reply[:40]!r})")
        while not self.tx.empty():        # anything a client sent before the link was ready
            self.tx.get_nowait()
        ident = reply.replace(b"\r", b" ").replace(b">", b"").replace(b"ATI", b"").strip().decode(errors="replace")
        self.backoff = 1.0
        gen = self.st["link_generation"] + 1
        log(f"link up: {addr} -> {ident!r} (generation {gen})")
        self.write_status(state="up", rfcomm_channel=CONF["channel"], link_generation=gen,
                          since=time.time(), last_error=None, adapter=ident)

    def bt_reader(self, s):
        while True:
            with self.bt_lock:
                if self.bt is not s:
                    return
            try:
                chunk = s.recv(4096)
            except socket.timeout:
                continue
            except OSError as e:
                self.on_closed(s, f"read error: {e}")
                return
            if not chunk:
                self.on_closed(s, "adapter closed the link")
                return
            self.on_rx(chunk)

    def probe(self, data, timeout):
        self.probe_buf = bytearray()
        self.write_raw(data)
        end = time.time() + timeout
        while time.time() < end and b">" not in self.probe_buf:
            time.sleep(0.02)
        out, self.probe_buf = bytes(self.probe_buf), None
        self.pending = False
        return out

    def write_raw(self, data):
        with self.bt_lock:
            s = self.bt
        if s is None:
            raise RuntimeError("link is down")
        s.sendall(data)
        self.last_activity = time.time()
        if not self.pending:
            self.pending = True
            self.last_tx = time.time()
        self.st["bytes_tx"] += len(data)

    def on_rx(self, chunk):
        self.last_activity = time.time()
        self.pending = False
        self.st["bytes_rx"] += len(chunk)
        if self.probe_buf is not None:
            self.probe_buf += chunk
            return
        with self.client_lock:
            c = self.client
        if c is not None:
            try:
                c.sendall(chunk)
            except OSError:
                pass

    def on_closed(self, s, why):
        with self.bt_lock:
            if self.bt is not s:
                return
            self.bt = None
        try:
            s.close()
        except OSError:
            pass
        log(f"link down: {why}")
        self.drop_client()
        self.write_status(state="down", last_error=why)

    def close_link(self):
        self.drop_client()
        with self.bt_lock:
            s, self.bt = self.bt, None
        if s is not None:
            try:
                s.close()
            except OSError:
                pass

    def drop_client(self):
        """Tell the TCP client the link is gone so it fails fast instead of waiting on a dead adapter."""
        with self.client_lock:
            c, self.client = self.client, None
        if c is not None:
            try:
                c.shutdown(socket.SHUT_RDWR)
                c.close()
            except OSError:
                pass
            self.st["client"] = None

    # ---------- tcp ----------
    def tcp_server(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.bind(("127.0.0.1", CONF["tcp_port"]))
        srv.listen(4)
        log(f"serving ELM327 on tcp://127.0.0.1:{CONF['tcp_port']}")
        while True:
            conn, addr = srv.accept()
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            with self.client_lock:
                old, self.client = self.client, conn
            if old is not None:
                try:
                    old.close()
                except OSError:
                    pass
            self.st["client"] = f"{addr[0]}:{addr[1]}"
            log(f"client connected {addr}")
            threading.Thread(target=self.client_reader, args=(conn,), daemon=True).start()

    def client_reader(self, conn):
        try:
            while True:
                data = conn.recv(4096)
                if not data:
                    break
                self.tx.put(data)
        except OSError:
            pass
        with self.client_lock:
            if self.client is conn:
                self.client = None
                self.st["client"] = None
        log("client disconnected")

    # ---------- main loop ----------
    def run(self):
        threading.Thread(target=self.tcp_server, daemon=True).start()
        last_status = 0
        while True:
            if self.bt is None:
                try:
                    if self.st["state"] == "up":
                        self.write_status(state="down")
                    self.open_link()
                    if self.st["link_generation"] > 1:
                        self.write_status(reconnects=self.st["reconnects"] + 1)
                except Exception as e:
                    log(f"connect failed: {e}")
                    self.write_status(state="down", last_error=str(e))
                    while not self.tx.empty():        # bytes meant for a dead link
                        self.tx.get_nowait()
                    # the adapter needs a few seconds after a dropped link before it accepts a new one
                    time.sleep(max(self.backoff, 3.0))
                    self.backoff = min(self.backoff * 2, 15.0)
                    continue

            try:
                item = self.tx.get(timeout=0.05)
                self.write_raw(item)
                while not self.tx.empty():
                    self.write_raw(self.tx.get_nowait())
            except queue.Empty:
                pass
            except Exception as e:
                log(f"write error: {e}")
                self.close_link()
                continue

            if (self.client is None and self.tx.empty() and not self.pending
                    and time.time() - self.last_activity > KEEPALIVE_SECONDS):
                try:
                    reply = self.probe(b"ATRV\r", 3.0)
                except Exception as e:
                    log(f"keep-alive failed: {e}")
                    self.close_link()
                    continue
                if b">" not in reply:
                    log("adapter did not answer keep-alive; reconnecting Bluetooth link")
                    self.write_status(stalls=self.st["stalls"] + 1, last_error="adapter stopped answering")
                    self.close_link()
                    continue
                m = re.findall(rb"(\d+\.\d+)\s*V", reply)
                if m:
                    self.st["battery_v"] = float(m[-1])

            if self.pending and time.time() - self.last_tx > STALL_SECONDS:
                log("adapter stopped answering; reconnecting Bluetooth link")
                self.write_status(stalls=self.st["stalls"] + 1, last_error="adapter stopped answering")
                self.pending = False
                self.close_link()
                continue

            if time.time() - last_status > 1:
                self.write_status()
                last_status = time.time()

    def shutdown(self, *_):
        log("shutting down")
        self.write_status(state="stopped")
        self.close_link()
        os._exit(0)


if __name__ == "__main__":
    if sys.platform != "win32":
        sys.exit("bt_bridge_win.py is for Windows. On macOS use bt_bridge.py (OBD Bridge.app).")
    b = Bridge()
    signal.signal(signal.SIGINT, b.shutdown)
    signal.signal(signal.SIGTERM, b.shutdown)
    try:
        b.run()
    except Exception:
        traceback.print_exc()
        b.write_status(state="crashed", last_error=traceback.format_exc(limit=2))
        raise
