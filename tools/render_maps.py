"""Render small piste maps for the watch from OpenStreetMap (Overpass API).

Output (per resort id N):
  watch-app/map<N>.png                       466x466, black background
  watch-app/res<N>.js                        runs/lifts in local metres + next-hop routing table
                                             (loaded on the watch with evalFile)
  android-bridge/app/src/main/assets/maps.json   geo bounds of every map, so the phone
                                               can turn a GPS fix into a pixel position.
Map data (c) OpenStreetMap contributors, ODbL.
"""
import heapq, json, math, os, sys, time, unicodedata, urllib.parse, urllib.request
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SIZE = 466
INSET = 0.13            # keep the drawing inside the round screen
OVERPASS = ["https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter"]
COLORS = {               # European piste colours; black runs drawn light grey so they show on black
    "novice": (60, 200, 90), "easy": (40, 120, 255), "intermediate": (255, 50, 40),
    "advanced": (215, 215, 215), "expert": (215, 215, 215), "freeride": (255, 150, 0),
}
DEFAULT_RUN = (150, 150, 150)
LIFT = (255, 215, 0)
LIFTS = {"cable_car", "gondola", "mixed_lift", "chair_lift", "drag_lift", "t-bar", "j-bar",
         "platter", "rope_tow", "magic_carpet"}


CACHE = os.path.join(ROOT, "tools", "osm-cache")


def overpass(q, cache_name):
    """Query Overpass with backoff across mirrors; keep the answer in tools/osm-cache so a
    busy Overpass later just reuses the last good data."""
    os.makedirs(CACHE, exist_ok=True)
    cpath = os.path.join(CACHE, cache_name + ".json")
    data = urllib.parse.urlencode({"data": q}).encode()
    if os.environ.get("OVERPASS_OFFLINE") and os.path.exists(cpath):
        return json.load(open(cpath))
    for attempt in range(0 if os.environ.get("OVERPASS_OFFLINE") else 8):
        url = OVERPASS[attempt % len(OVERPASS)]
        try:
            req = urllib.request.Request(url, data, {"User-Agent": "ski-conditions-map-render/0.1"})
            body = urllib.request.urlopen(req, timeout=180).read()
            j = json.loads(body)
            if not j.get("elements"):
                raise ValueError("empty answer")
            with open(cpath, "w") as f:
                json.dump(j, f, separators=(",", ":"))
            return j
        except Exception as e:
            print("overpass retry", attempt, url, e, file=sys.stderr)
            time.sleep(min(20 * (attempt + 1), 90))
    if os.path.exists(cpath):
        print("using cached OSM data for", cache_name, file=sys.stderr)
        return json.load(open(cpath))
    raise RuntimeError("overpass failed and no cache for " + cache_name)


def ascii_name(s):
    cyr = dict(zip("абвгдежзийклмнопрстуфхцчшщъьюя",
                   "a b v g d e zh z i y k l m n o p r s t u f h ts ch sh sht a y yu ya".split()))
    out = "".join(cyr.get(c.lower(), c).upper() if c.lower() in cyr else c for c in s)
    out = unicodedata.normalize("NFKD", out).encode("ascii", "ignore").decode()
    return " ".join(out.upper().split())[:18]


def label(t, kind):
    n = t.get("piste:name") or t.get("name:en") or t.get("name") or t.get("piste:ref") or t.get("ref") or ""
    return ascii_name(n) or kind


def simplify(pts, tol):
    """Douglas-Peucker on (x, y) metre points."""
    if len(pts) < 3:
        return pts
    (x1, y1), (x2, y2) = pts[0], pts[-1]
    dx, dy = x2 - x1, y2 - y1
    L = math.hypot(dx, dy) or 1
    best, idx = 0, 0
    for i in range(1, len(pts) - 1):
        d = abs(dy * (pts[i][0] - x1) - dx * (pts[i][1] - y1)) / L
        if d > best:
            best, idx = d, i
    if best <= tol:
        return [pts[0], pts[-1]]
    return simplify(pts[:idx + 1], tol)[:-1] + simplify(pts[idx:], tol)


def orient(elems):
    """Runs must go downhill and lifts uphill. Use OpenSkiMap elevations when present,
    else ask Open-Meteo's elevation API for the two ends."""
    need = [e for e in elems if not e.get("ele")]
    pts = [p for e in need for p in (e["g"][0], e["g"][-1])]
    got = []
    for i in range(0, len(pts), 100):
        chunk = pts[i:i + 100]
        url = ("https://api.open-meteo.com/v1/elevation?latitude=" + ",".join("%.5f" % p[0] for p in chunk)
               + "&longitude=" + ",".join("%.5f" % p[1] for p in chunk))
        try:
            got += json.load(urllib.request.urlopen(url, timeout=60))["elevation"]
        except Exception as ex:
            print("elevation lookup failed", ex, file=sys.stderr)
            got += [None] * len(chunk)
    for k, e in enumerate(need):
        e["ele"] = [got[2 * k], got[2 * k + 1]]
    flipped = 0
    for e in elems:
        a, b = e["ele"][0], e["ele"][-1]
        if a is None or b is None:
            continue
        if (e["k"] == "R" and a < b - 2) or (e["k"] == "L" and a > b + 2):
            e["g"] = e["g"][::-1]; e["ele"] = e["ele"][::-1]; flipped += 1
    print("oriented", len(elems), "elements, flipped", flipped, "; elevations looked up for", len(need), flush=True)


def write_graph(r, elems, lat_c, lon_c, scale):
    """Elements in local metres (x east, y north from map centre) plus a next-hop table:
    nh[e][t] = element to take after e to reach lift t (-1 none). Runs go downhill in
    their drawn direction, lifts go bottom->top (OSM convention)."""
    k = math.cos(math.radians(lat_c))
    m_per_deg = 111320.0

    def loc(p):
        return ((p[1] - lon_c) * k * m_per_deg, (p[0] - lat_c) * m_per_deg)

    orient(elems)
    for e in elems:
        e["m"] = simplify([loc(p) for p in e["g"]], 8)
        e["len"] = sum(math.dist(a, b) for a, b in zip(e["m"], e["m"][1:]))
    n = len(elems)
    JOIN = 120.0
    WALK = 450.0

    def near_poly(p, poly):
        best = 1e18
        for a, b in zip(poly, poly[1:]):
            ax, ay = a; bx, by = b
            dx, dy = bx - ax, by - ay
            L2 = dx * dx + dy * dy or 1
            u = max(0, min(1, ((p[0] - ax) * dx + (p[1] - ay) * dy) / L2))
            best = min(best, math.hypot(p[0] - ax - u * dx, p[1] - ay - u * dy))
        return best

    # edges: from end of A to B (B a lift: near its bottom station; B a run: anywhere along it)
    adj = [[] for _ in range(n)]
    for i, a in enumerate(elems):
        end = a["m"][-1]
        for j, b in enumerate(elems):
            if i == j:
                continue
            d = math.dist(end, b["m"][0]) if b["k"] == "L" else near_poly(end, b["m"])
            if d <= JOIN:
                w = b["len"] * (0.3 if b["k"] == "L" else 1.0) + d
                adj[i].append((j, w))
            elif b["k"] == "L" and d <= WALK:      # short walk/skate to a lift station
                adj[i].append((j, b["len"] * 0.3 + d * 6))
    lifts = [i for i, e in enumerate(elems) if e["k"] == "L"]
    rev = [[] for _ in range(n)]
    for i in range(n):
        for j, w in adj[i]:
            rev[j].append((i, w))
    nh = [[-1] * len(lifts) for _ in range(n)]
    for ti, t in enumerate(lifts):
        dist = {t: 0.0}; nxt = {t: t}
        pq = [(0.0, t)]
        while pq:
            d, v = heapq.heappop(pq)
            if d > dist.get(v, 1e18):
                continue
            for u, w in rev[v]:
                nd = d + w
                if nd < dist.get(u, 1e18):
                    dist[u] = nd; nxt[u] = v
                    heapq.heappush(pq, (nd, u))
        for u, v in nxt.items():
            nh[u][ti] = v if u != t else t
    data = {
        "c": [round(lat_c, 6), round(lon_c, 6)],
        "mpp": round(1 / scale * m_per_deg, 3),
        "e": [[e["k"], e["n"], e["d"], [int(round(v)) for p in e["m"] for v in p]] for e in elems],
        "lifts": lifts,
        "nh": nh,
    }
    # SuuntoPlus only packs ext<N>.js files, and evalFile expects a function expression
    path = os.path.join(ROOT, "watch-app", f"ext{4 + r['id']}.js")
    with open(path, "w") as f:
        f.write("function(){return " + json.dumps(data, separators=(",", ":")) + ";}")
    print(r["name"], "graph", n, "elements", sum(len(a) for a in adj), "edges", os.path.getsize(path), "bytes")


def render(r):
    q = f"""[out:json][timeout:120];
    (way["piste:type"="downhill"](around:{r['radius_m']},{r['lat']},{r['lon']});
     way["aerialway"](around:{r['radius_m']},{r['lat']},{r['lon']}););
    out tags geom;"""
    els = overpass(q, "resort%d" % r["id"])["elements"]
    runs, lifts, elems = [], [], []
    for e in els:
        t = e.get("tags", {}); g = [(p["lat"], p["lon"]) for p in e.get("geometry", [])]
        if len(g) < 2:
            continue
        ele = e.get("ele")
        if t.get("aerialway") in LIFTS:
            lifts.append(g)
            elems.append({"k": "L", "n": label(t, "LIFT"), "d": t.get("aerialway"), "g": g, "ele": ele})
        elif t.get("piste:type") == "downhill" and t.get("area") != "yes":
            runs.append((t.get("piste:difficulty", ""), g))
            elems.append({"k": "R", "n": label(t, "RUN"), "d": t.get("piste:difficulty", ""), "g": g, "ele": ele})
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
    write_graph(r, elems, cy, cx / k, scale)
    return {"id": r["id"], "name": r["name"], "size": SIZE, **bounds}


def main():
    resorts = json.load(open(os.path.join(ROOT, "tools", "resorts.json")))
    maps = []
    old = {}
    adir0 = os.path.join(ROOT, "android-bridge", "app", "src", "main", "assets", "maps.json")
    if os.path.exists(adir0):
        old = {m["id"]: m for m in json.load(open(adir0))}
    for r in resorts:
        try:
            maps.append(render(r))
        except Exception as e:      # keep the previous map for this resort
            print("SKIPPED", r["name"], e, file=sys.stderr)
            if r["id"] in old and os.path.exists(os.path.join(ROOT, "watch-app", "res%d.js" % r["id"])):
                maps.append(old[r["id"]])
        time.sleep(10)
    if not maps:
        raise SystemExit("no maps at all")
    adir = os.path.join(ROOT, "android-bridge", "app", "src", "main", "assets")
    os.makedirs(adir, exist_ok=True)
    json.dump(maps, open(os.path.join(adir, "maps.json"), "w"), indent=1)
    idx = [[m["id"], m["name"], round(m["north"], 5), round(m["south"], 5), round(m["west"], 5), round(m["east"], 5)] for m in maps]
    with open(os.path.join(ROOT, "watch-app", "ext3.js"), "w") as f:
        f.write("function(){return " + json.dumps(idx, separators=(",", ":")) + ";}")


if __name__ == "__main__":
    main()
