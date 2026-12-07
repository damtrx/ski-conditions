"""Render small piste maps for the watch from OpenStreetMap (Overpass API).

Output (per resort id N):
  watch-app/map<N>.png                       466x466, black background
  android-bridge/app/src/main/assets/maps.json   geo bounds of every map, so the phone
                                               can turn a GPS fix into a pixel position.
Map data (c) OpenStreetMap contributors, ODbL.
"""
import json, math, os, sys, time, urllib.parse, urllib.request
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SIZE = 466
INSET = 0.13            # keep the drawing inside the round screen
OVERPASS = "https://overpass-api.de/api/interpreter"
COLORS = {               # European piste colours; black runs drawn light grey so they show on black
    "novice": (60, 200, 90), "easy": (40, 120, 255), "intermediate": (255, 50, 40),
    "advanced": (215, 215, 215), "expert": (215, 215, 215), "freeride": (255, 150, 0),
}
DEFAULT_RUN = (150, 150, 150)
LIFT = (255, 215, 0)
LIFTS = {"cable_car", "gondola", "mixed_lift", "chair_lift", "drag_lift", "t-bar", "j-bar",
         "platter", "rope_tow", "magic_carpet"}


def overpass(q):
    data = urllib.parse.urlencode({"data": q}).encode()
    for attempt in range(4):
        try:
            req = urllib.request.Request(OVERPASS, data, {"User-Agent": "ski-conditions-map-render/0.1"})
            return json.load(urllib.request.urlopen(req, timeout=180))
        except Exception as e:
            print("overpass retry", attempt, e, file=sys.stderr)
            time.sleep(20)
    raise SystemExit("overpass failed")


def render(r):
    q = f"""[out:json][timeout:120];
    (way["piste:type"="downhill"](around:{r['radius_m']},{r['lat']},{r['lon']});
     way["aerialway"](around:{r['radius_m']},{r['lat']},{r['lon']}););
    out tags geom;"""
    els = overpass(q)["elements"]
    runs, lifts = [], []
    for e in els:
        t = e.get("tags", {}); g = [(p["lat"], p["lon"]) for p in e.get("geometry", [])]
        if len(g) < 2:
            continue
        if t.get("aerialway") in LIFTS:
            lifts.append(g)
        elif t.get("piste:type") == "downhill" and t.get("area") != "yes":
            runs.append((t.get("piste:difficulty", ""), g))
    pts = [p for _, g in runs for p in g] + [p for g in lifts for p in g]
    if not pts:
        raise SystemExit(f"no pistes for {r['name']}")
    lat0 = sum(p[0] for p in pts) / len(pts)
    k = math.cos(math.radians(lat0))
    xs = [p[1] * k for p in pts]; ys = [p[0] for p in pts]
    minx, maxx, miny, maxy = min(xs), max(xs), min(ys), max(ys)
    span = max(maxx - minx, maxy - miny) * 1.04
    cx, cy = (minx + maxx) / 2, (miny + maxy) / 2
    draw_px = SIZE * (1 - 2 * INSET)
    scale = draw_px / span                    # px per degree-of-latitude
    # Geo bounds of the full 466 px image (for the phone)
    half = SIZE / 2 / scale
    bounds = {"north": cy + half, "south": cy - half, "west": (cx - half) / k, "east": (cx + half) / k}

    def px(p):
        return (SIZE / 2 + (p[1] * k - cx) * scale, SIZE / 2 - (p[0] - cy) * scale)

    img = Image.new("RGB", (SIZE, SIZE), (0, 0, 0))
    d = ImageDraw.Draw(img)
    order = ["", "freeride", "novice", "easy", "intermediate", "advanced", "expert"]
    for diff, g in sorted(runs, key=lambda x: order.index(x[0]) if x[0] in order else 0):
        d.line([px(p) for p in g], fill=COLORS.get(diff, DEFAULT_RUN), width=4, joint="curve")
    for g in lifts:
        a, b = px(g[0]), px(g[-1])
        d.line([a, b], fill=LIFT, width=2)
        for q in (a, b):
            d.rectangle([q[0] - 3, q[1] - 3, q[0] + 3, q[1] + 3], fill=LIFT)
    img = img.quantize(colors=16, method=Image.Quantize.MEDIANCUT).convert("RGB")
    out = os.path.join(ROOT, "watch-app", f"map{r['id']}.png")
    img.save(out, optimize=True)
    print(r["name"], len(runs), "runs", len(lifts), "lifts", os.path.getsize(out), "bytes")
    return {"id": r["id"], "name": r["name"], "size": SIZE, **bounds}


def main():
    resorts = json.load(open(os.path.join(ROOT, "tools", "resorts.json")))
    maps = []
    for r in resorts:
        maps.append(render(r))
        time.sleep(5)
    adir = os.path.join(ROOT, "android-bridge", "app", "src", "main", "assets")
    os.makedirs(adir, exist_ok=True)
    json.dump(maps, open(os.path.join(adir, "maps.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
