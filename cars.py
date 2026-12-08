"""Car profiles: cars/<id>.json, the active one named in cars/active.txt. Each car keeps its data in logs/<id>/."""
import json, os, glob

HERE = os.path.dirname(os.path.abspath(__file__))
CARS = os.path.join(HERE, "cars")
# OBD_DATA_DIR (set by the Android app) moves everything the dashboard writes out of the code folder,
# which the app replaces on every update: logs/trips, the chosen car, and profiles changed at runtime
# (fill-up calibration). Without it (laptop, Termux) everything stays next to the code, as before.
DATA = os.environ.get("OBD_DATA_DIR")
LOGS = os.path.join(DATA, "logs") if DATA else os.path.join(HERE, "logs")
USER_CARS = os.path.join(DATA, "cars") if DATA else CARS


def ids():
    found = set()
    for d in {CARS, USER_CARS}:
        found.update(os.path.splitext(os.path.basename(p))[0] for p in glob.glob(os.path.join(d, "*.json")))
    return sorted(found)


def load(cid):
    bundled, saved = os.path.join(CARS, cid + ".json"), os.path.join(USER_CARS, cid + ".json")
    prof = {}
    if os.path.exists(bundled):
        with open(bundled, encoding="utf-8") as f:
            prof = json.load(f)
    if saved != bundled and os.path.exists(saved):     # a runtime-saved copy wins over the bundled one;
        with open(saved, encoding="utf-8") as f:       # anything it lacks (e.g. a new "variants" list
            prof.update(json.load(f))                  # shipped in an app update) comes from the bundle
    if not prof:
        raise FileNotFoundError(f"no car profile {cid!r}")
    return prof


# What the owner may change from the dashboard ("My car" -> Car settings). Everything else in the
# profile (calibration, matching, engine maths) stays as shipped.
EDITABLE = ("name", "variant", "fuel_price", "currency")


def update_settings(cid, changes):
    """Validate and save the owner-editable fields. Returns the updated profile; raises ValueError."""
    p = load(cid)
    if "name" in changes:
        name = str(changes["name"]).strip()
        if not 1 <= len(name) <= 40:
            raise ValueError("Car name must be 1 to 40 characters")
        p["name"] = name
    if "currency" in changes:
        cur = str(changes["currency"]).strip()
        if not 1 <= len(cur) <= 4:
            raise ValueError("Currency must be 1 to 4 characters, e.g. ₹ or Rs")
        p["currency"] = cur
    if "fuel_price" in changes:
        try:
            price = round(float(changes["fuel_price"]), 2)
        except (TypeError, ValueError):
            raise ValueError("Fuel price must be a number")
        if not 0 < price < 100000:
            raise ValueError("Fuel price must be more than 0")
        p["fuel_price"] = price
    if "variant" in changes:
        variants = p.get("variants") or []
        pick = next((v for v in variants if v.get("label") == changes["variant"]), None)
        if pick:
            p["variant"] = pick["label"]
            for k in ("engine", "displacement_l"):          # the variant decides the engine maths
                if k in pick:
                    p[k] = pick[k]
        elif changes["variant"] != p.get("variant"):
            raise ValueError("Pick a variant from the list")
    save(p)
    return p


def active_file():
    """Where the chosen car is remembered. Replay mode points OBD_ACTIVE_FILE at its own file, so playing
    back the sample drives (Creta / Swift) never changes the car used for the real, live dashboard."""
    return os.environ.get("OBD_ACTIVE_FILE") or os.path.join(DATA or CARS, "active.txt")


def default_id():
    """The profile marked "default": true (e.g. the owner's own car), else the first one alphabetically."""
    for cid in ids():
        try:
            if load(cid).get("default"):
                return cid
        except Exception:
            pass
    return (ids() or ["default"])[0]


def active_id():
    try:
        with open(active_file(), encoding="utf-8") as f:
            cid = f.read().strip()
        if cid in ids():
            return cid
    except Exception:
        pass
    return default_id()


def active():
    try:
        return load(active_id())
    except Exception:
        return {}


def set_active(cid):
    if cid not in ids():
        raise ValueError(f"no car profile {cid!r}")
    with open(active_file(), "w", encoding="utf-8") as f:
        f.write(cid)


def save(profile):
    os.makedirs(USER_CARS, exist_ok=True)
    if USER_CARS != CARS:                       # the variant list always comes from the shipped profile,
        profile = {k: v for k, v in profile.items() if k != "variants"}    # so app updates can extend it
    with open(os.path.join(USER_CARS, profile["id"] + ".json"), "w", encoding="utf-8") as f:
        json.dump(profile, f, indent=1, ensure_ascii=False)


def car_dir(cid=None):
    root = os.environ.get("OBD_DATA_ROOT") or LOGS        # replay mode points this at a copy of sample_data/
    d = os.path.join(root, cid or active_id())
    os.makedirs(d, exist_ok=True)
    return d


def match(vin=None, cal_ids=()):
    """Which profile does this car look like? VIN first, then calibration-number prefix."""
    for cid in ids():
        m = load(cid).get("match", {})
        if vin and m.get("vin") == vin:
            return cid
    for cid in ids():
        m = load(cid).get("match", {})
        if m.get("cal_prefix") and any((c or "").startswith(m["cal_prefix"]) for c in cal_ids or ()):
            return cid
    return None


def listing():
    a = active_id()
    out = []
    for cid in ids():
        p = load(cid)
        out.append({"id": cid, "name": p.get("name"), "short": p.get("short"), "variant": p.get("variant"),
                    "variants": [v.get("label") for v in p.get("variants") or []],
                    "fuel_price": p.get("fuel_price"), "currency": p.get("currency"),
                    "year": p.get("year"), "make": p.get("make"), "logo": p.get("logo"), "active": cid == a})
    return out
