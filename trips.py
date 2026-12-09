"""
Trip history: each finished trip is saved as logs/trips/<id>.json with its summary,
a 1-second time series (for charts) and computed highlights.

    .venv/bin/python trips.py backfill START END     # rebuild a trip from the CSV logs (unix times)
"""
import csv, glob, json, os, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
def tdir():
    import cars
    d = os.path.join(cars.car_dir(), "trips")
    os.makedirs(d, exist_ok=True)
    return d
SERIES = ["SPEED", "RPM", "ENGINE_LOAD", "THROTTLE_POS", "INTAKE_PRESSURE", "COOLANT_TEMP", "TIMING_ADVANCE", "LPH"]
SPEED_BANDS = [(0, 1, "Stopped"), (1, 20, "1–20 km/h"), (20, 40, "20–40"), (40, 60, "40–60"), (60, 80, "60–80"), (80, 999, "80+")]
RPM_BANDS = [(0, 1000, "Idle (<1000)"), (1000, 2000, "1000–2000"), (2000, 3000, "2000–3000"), (3000, 4000, "3000–4000"), (4000, 99999, "4000+")]


def lph(rpm, mapk, iat, lam, disp=1.591e-3, ve=0.85):
    if None in (rpm, mapk, iat) or rpm <= 300:
        return 0.0
    air = (mapk * 1000) * (disp * rpm / 120.0) * ve / (287.05 * (iat + 273.15)) * 1000.0
    return air / (14.7 * (lam or 1.0)) * 3600 / 745.0


def highlights(series):
    t, spd, rpm = series["t"], series["SPEED"], series["RPM"]
    h = {}
    if not t:
        return h
    i = max(range(len(spd)), key=lambda k: spd[k] or 0)
    h["top_speed"] = {"value": spd[i], "at": t[i]}
    i = max(range(len(rpm)), key=lambda k: rpm[k] or 0)
    h["max_rpm"] = {"value": rpm[i], "at": t[i]}
    # hardest acceleration: biggest speed gain over ~3 seconds
    best, at = 0.0, None
    for k in range(len(t)):
        j = k
        while j + 1 < len(t) and t[j + 1] - t[k] <= 3.0:
            j += 1
        if j > k and t[j] > t[k] and spd[j] is not None and spd[k] is not None:
            a = (spd[j] - spd[k]) / (t[j] - t[k])
            if a > best:
                best, at = a, t[k]
    h["hardest_accel"] = {"value": round(best, 2), "unit": "km/h per second", "at": at}
    # hardest braking
    best, at = 0.0, None
    for k in range(len(t)):
        j = k
        while j + 1 < len(t) and t[j + 1] - t[k] <= 3.0:
            j += 1
        if j > k and t[j] > t[k] and spd[j] is not None and spd[k] is not None:
            a = (spd[k] - spd[j]) / (t[j] - t[k])
            if a > best:
                best, at = a, t[k]
    h["hardest_brake"] = {"value": round(best, 2), "unit": "km/h per second", "at": at}
    # longest stop with the engine running
    run, start, longest, lstart = 0.0, None, 0.0, None
    for k in range(1, len(t)):
        if (spd[k] or 0) < 1 and (rpm[k] or 0) > 300:
            if start is None:
                start = t[k - 1]
            if t[k] - start > longest:
                longest, lstart = t[k] - start, start
        else:
            start = None
    h["longest_stop"] = {"value": round(longest), "at": lstart}
    # time spent per band
    def bands(vals, edges):
        out = [0.0] * len(edges)
        for k in range(1, len(t)):
            v, dt = vals[k - 1], min(t[k] - t[k - 1], 5)
            if v is None:
                continue
            for n, (lo, hi, _) in enumerate(edges):
                if lo <= v < hi:
                    out[n] += dt
                    break
        return [{"label": e[2], "seconds": round(s)} for e, s in zip(edges, out)]
    h["speed_bands"] = bands(spd, SPEED_BANDS)
    h["rpm_bands"] = bands([r if (r or 0) > 300 else None for r in rpm], RPM_BANDS)
    # stop-start count
    stops, moving = 0, False
    for v in spd:
        if (v or 0) >= 5:
            moving = True
        elif moving and (v or 0) < 1:
            stops, moving = stops + 1, False
    h["stops"] = stops
    return h


def save(summary, series, started, ended):
    DIR = tdir()
    tid = time.strftime("%Y%m%d-%H%M%S", time.localtime(started))
    doc = {"id": tid, "started": started, "ended": ended, "summary": summary, "series": series, "highlights": highlights(series)}
    with open(os.path.join(DIR, tid + ".json"), "w", encoding="utf-8") as f:
        json.dump(doc, f)
    return tid


def index():
    out = []
    for p in sorted(glob.glob(os.path.join(tdir(), "*.json")), reverse=True):
        try:
            with open(p, encoding="utf-8") as f:
                d = json.load(f)
            out.append({"id": d["id"], "started": d["started"], "ended": d["ended"], "summary": d["summary"],
                        "highlights": {k: v for k, v in d.get("highlights", {}).items() if k in ("top_speed", "max_rpm", "hardest_accel", "stops")}})
        except Exception:
            continue
    return out


def load(tid):
    p = os.path.join(tdir(), os.path.basename(tid) + ".json")
    with open(p, encoding="utf-8") as f:
        return json.load(f)


def delete(tid):
    """Remove a trip from Past trips. The file is moved to trips/deleted/ (not erased), so a backup
    copy stays in the app's files; it no longer shows anywhere in the app or on Android Auto."""
    import re
    tid = os.path.basename(str(tid))
    if not re.fullmatch(r"[0-9A-Za-z_-]{1,40}", tid):
        raise ValueError("bad trip id")
    src = os.path.join(tdir(), tid + ".json")
    if not os.path.isfile(src):
        raise FileNotFoundError(tid)
    bin_ = os.path.join(tdir(), "deleted")
    os.makedirs(bin_, exist_ok=True)
    dst = os.path.join(bin_, tid + ".json")
    if os.path.exists(dst):                       # deleted before (re-imported since): keep both copies
        dst = os.path.join(bin_, f"{tid}-{int(time.time())}.json")
    os.replace(src, dst)
    return True


# ---- exports (Past trips tab) ----
SUMMARY_COLS = [("distance_km", "Distance (km)"), ("fuel_l", "Fuel (L)"), ("avg_kmpl", "Mileage (km/L)"),
                ("cost", "Cost"), ("avg_speed", "Average speed (km/h)"), ("max_speed", "Top speed (km/h)"),
                ("max_rpm", "Highest rpm"), ("idle_s", "Idling (s)"), ("moving_s", "Moving (s)"),
                ("engine_s", "Engine running (s)")]


def _csv(rows):
    import io
    buf = io.StringIO()
    csv.writer(buf).writerows(rows)
    return buf.getvalue()


def _when(t):
    return time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(t)) if t else ""


def summary_csv():
    """One row per past trip."""
    rows = [["Trip", "Started", "Ended", "Duration (min)"] + [h for _, h in SUMMARY_COLS] + ["Currency"]]
    for t in index():
        s = t.get("summary") or {}
        dur = round((t["ended"] - t["started"]) / 60, 1) if t.get("ended") and t.get("started") else ""
        hl = t.get("highlights") or {}
        vals = []
        for k, _ in SUMMARY_COLS:
            v = s.get(k)
            if v is None and k == "max_speed":
                v = (hl.get("top_speed") or {}).get("value")
            if v is None and k == "avg_speed" and s.get("moving_s"):
                v = round(s.get("distance_km", 0) / (s["moving_s"] / 3600), 1)
            if v is None and k == "max_rpm":
                v = (hl.get("max_rpm") or {}).get("value")
            if v is None and k == "engine_s" and (s.get("idle_s") is not None or s.get("moving_s") is not None):
                v = round((s.get("idle_s") or 0) + (s.get("moving_s") or 0))
            vals.append("" if v is None else v)
        rows.append([t["id"], _when(t.get("started")), _when(t.get("ended")), dur] + vals + [s.get("currency", "")])
    return _csv(rows)


# ---- import (Past trips → Import trips) ----
# Reads the file "Export all trips (CSV)" writes. Columns are matched by name, in any order; only
# Started and Distance (km) are required. Existing trips are never changed: a trip whose id or start
# time is already saved is skipped as a duplicate.
IMPORT_MAX_ROWS = 5000
_NUM_LIMITS = {"distance_km": 5000, "fuel_l": 500, "avg_kmpl": 100, "cost": 1e7, "avg_speed": 400,
               "max_speed": 400, "max_rpm": 12000, "idle_s": 7 * 86400, "moving_s": 7 * 86400, "engine_s": 7 * 86400}
_DATE_FORMATS = ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M", "%Y-%m-%dT%H:%M:%S", "%Y-%m-%dT%H:%M",
                 "%d/%m/%Y %H:%M:%S", "%d/%m/%Y %H:%M", "%d-%m-%Y %H:%M:%S", "%d-%m-%Y %H:%M")


def _norm(h):
    return " ".join((h or "").replace("\ufeff", "").strip().lower().split())


def _parse_when(v):
    v = (v or "").strip()
    for f in _DATE_FORMATS:
        try:
            return time.mktime(time.strptime(v, f))
        except ValueError:
            continue
    raise ValueError(f"date/time '{v}' not recognised (use YYYY-MM-DD HH:MM:SS)")


def _parse_num(v, key):
    v = (v or "").strip().replace(",", "")
    if v == "":
        return None
    try:
        x = float(v)
    except ValueError:
        raise ValueError(f"'{v}' is not a number")
    if x != x or x in (float("inf"), float("-inf")) or x < 0 or x > _NUM_LIMITS.get(key, 1e9):
        raise ValueError(f"{v} is out of range")
    return x


def import_csv(data, default_currency=""):
    """Returns {"imported", "duplicates", "invalid", "errors": [...], "fatal": str|None, "ids": [...]}."""
    import io, math, re
    res = {"imported": 0, "duplicates": 0, "invalid": 0, "errors": [], "fatal": None, "ids": []}
    try:
        text = data.decode("utf-8-sig") if isinstance(data, bytes) else data.lstrip("\ufeff")
    except UnicodeDecodeError:
        res["fatal"] = "The file isn't UTF-8 text. Export it as CSV (UTF-8) and try again."
        return res
    rows = list(csv.reader(io.StringIO(text)))
    rows = [r for r in rows if any(c.strip() for c in r)]
    if not rows:
        res["fatal"] = "The file is empty."
        return res
    head = [_norm(h) for h in rows[0]]
    want = {"trip": "trip", "started": "started", "ended": "ended", "duration (min)": "duration_min",
            "currency": "currency"}
    want.update({_norm(h): k for k, h in SUMMARY_COLS})
    col = {}
    for i, h in enumerate(head):
        if h in want and want[h] not in col:
            col[want[h]] = i
    missing = [n for n, k in (("Started", "started"), ("Distance (km)", "distance_km")) if k not in col]
    if missing:
        res["fatal"] = ("This doesn't look like a Kushaq OBD trips file: missing column " + ", ".join(missing)
                        + ". Use a file made with Export all trips (CSV).")
        return res
    body = rows[1:]
    if len(body) > IMPORT_MAX_ROWS:
        res["fatal"] = f"Too many rows ({len(body)}). Import at most {IMPORT_MAX_ROWS} trips at a time."
        return res

    DIR = tdir()
    known_ids = {os.path.basename(p)[:-5] for p in glob.glob(os.path.join(DIR, "*.json"))}
    known_starts = set()
    for t in index():
        known_starts.add(round(t.get("started") or 0))

    def err(n, msg):
        res["invalid"] += 1
        if len(res["errors"]) < 25:
            res["errors"].append(f"Row {n}: {msg}")

    for n, r in enumerate(body, start=2):
        get = lambda k: r[col[k]] if k in col and col[k] < len(r) else ""
        try:
            started = _parse_when(get("started"))
            ended = None
            if get("ended").strip():
                ended = _parse_when(get("ended"))
            dur = _parse_num(get("duration_min"), "duration_min") if "duration_min" in col else None
            if ended is None and dur is not None:
                ended = started + dur * 60
            if ended is None:
                raise ValueError("no end time or duration")
            if ended < started:
                raise ValueError("ends before it starts")
            if ended - started > 7 * 86400:
                raise ValueError("longer than a week")
            if started > time.time() + 86400:
                raise ValueError("starts in the future")
            summ = {}
            for k, h in SUMMARY_COLS:
                if k in col:
                    try:
                        v = _parse_num(get(k), k)
                    except ValueError as e:
                        raise ValueError(f"{h}: {e}")
                    if v is not None:
                        summ[k] = v
            if "distance_km" not in summ:
                raise ValueError("Distance (km) is empty")
            if "engine_s" not in summ and ("idle_s" in summ or "moving_s" in summ):
                summ["engine_s"] = summ.get("idle_s", 0) + summ.get("moving_s", 0)
            if "avg_kmpl" not in summ and summ.get("fuel_l", 0) > 0.02 and summ["distance_km"] > 0.2:
                summ["avg_kmpl"] = round(summ["distance_km"] / summ["fuel_l"], 1)
            summ["currency"] = (get("currency").strip() or default_currency)[:4]
            summ["imported"] = True
        except ValueError as e:
            err(n, str(e))
            continue
        tid = get("trip").strip()
        if not re.fullmatch(r"\d{8}-\d{6}", tid):
            tid = time.strftime("%Y%m%d-%H%M%S", time.localtime(started))
        if tid in known_ids or round(started) in known_starts:
            res["duplicates"] += 1
            continue
        hl = {}
        if summ.get("max_speed") is not None:
            hl["top_speed"] = {"value": summ["max_speed"], "at": None}
        if summ.get("max_rpm") is not None:
            hl["max_rpm"] = {"value": summ["max_rpm"], "at": None}
        doc = {"id": tid, "started": started, "ended": ended, "summary": summ, "imported": True,
               "series": {k: [] for k in ["t"] + SERIES}, "highlights": hl}
        try:
            with open(os.path.join(DIR, tid + ".json"), "x", encoding="utf-8") as f:     # "x": never overwrite
                json.dump(doc, f)
        except FileExistsError:
            res["duplicates"] += 1
            continue
        except OSError as e:
            err(n, f"could not save ({e})")
            continue
        known_ids.add(tid)
        known_starts.add(round(started))
        res["imported"] += 1
        res["ids"].append(tid)
    return res


def trip_csv(tid):
    """One trip, second by second (the same series the trip charts use)."""
    d = load(tid)
    ser = d.get("series") or {}
    t = ser.get("t") or []
    names = [k for k in SERIES if k in ser]
    rows = [["time", "seconds"] + names]
    t0 = t[0] if t else 0
    for i, ti in enumerate(t):
        rows.append([_when(ti), round(ti - t0, 1)] + ["" if ser[k][i] is None else ser[k][i] for k in names])
    return _csv(rows)


def backfill(start, end, summary=None):
    """Rebuild a trip's 1-second series from the dashboard's CSV logs."""
    rows = []
    import cars
    for p in glob.glob(os.path.join(cars.LOGS, "drive-*.csv")):
        with open(p, encoding="utf-8") as f:
            r = csv.reader(f)
            next(r, None)
            for ts, name, val, unit in r:
                t = float(ts)
                if start <= t <= end:
                    rows.append((t, name, float(val)))
    rows.sort()
    cur = {}
    series = {k: [] for k in ["t"] + SERIES}
    nxt = start
    for t, name, v in rows:
        cur[name] = v
        if t >= nxt:
            series["t"].append(round(t, 1))
            for k in SERIES:
                if k == "LPH":
                    series[k].append(round(lph(cur.get("RPM"), cur.get("INTAKE_PRESSURE"), cur.get("INTAKE_TEMP"), cur.get("COMMANDED_EQUIV_RATIO")), 2))
                else:
                    series[k].append(cur.get(k))
            nxt = t + 1.0
    return save(summary or {}, series, start, end)


if __name__ == "__main__":
    if len(sys.argv) >= 4 and sys.argv[1] == "backfill":
        s, e = float(sys.argv[2]), float(sys.argv[3])
        summary = None
        if len(sys.argv) > 4:
            with open(sys.argv[4]) as f:
                summary = json.load(f)
        print("saved", backfill(s, e, summary))
