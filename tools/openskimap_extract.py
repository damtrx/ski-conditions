"""Build per-resort ski data from OpenSkiMap's bulk GeoJSON (no Overpass needed).

Downloads ski_areas / runs / lifts GeoJSON from OpenSkiMap (data (c) OpenStreetMap
contributors, ODbL; processed by OpenSkiMap), keeps the ski areas in COUNTRIES and writes:
  android-bridge/app/src/main/assets/resorts/index.json   [{id,name,lat,lon,country,runs,lifts}]
  android-bridge/app/src/main/assets/resorts/<id>.json    {"r":[[name,difficulty,[lat,lon,...]],...],"l":[[name,type,[...]]]}
  tools/osm-cache/osm-resort<N>.json for the watch renderer (same shape as an Overpass answer)
"""
import gzip, json, os, re, sys, urllib.request, unicodedata

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASE = "https://tiles.openskimap.org/geojson/"
# Bundled with runs and lifts: Europe + Turkey + Georgia (ISO 3166-1 alpha-2).
# Every other ski area in the world goes into world.json (name, place, counts only);
# the app downloads its runs/lifts from OpenStreetMap the first time it is opened.
COUNTRIES = set("""AD AL AT BA BE BG BY CH CY CZ DE DK EE ES FI FR GB GR HR HU IE IS IT LI LT LU LV
MC MD ME MK MT NL NO PL PT RO RS SE SI SK SM UA XK TR GE""".split())
BBOX = {"BG": (41.2, 44.3, 22.3, 28.7)}   # fallback when a feature has no country code
WATCH = {"bansko": 0, "borovets": 1, "pamporovo": 2}   # name -> watch map id
TMP = os.environ.get("RUNNER_TEMP", "/tmp")


def fetch(name):
    path = os.path.join(TMP, name)
    if not os.path.exists(path):
        url = BASE + name
        print("downloading", url, flush=True)
        req = urllib.request.Request(url, headers={"User-Agent": "ski-conditions-extract/0.1"})
        with urllib.request.urlopen(req, timeout=600) as r, open(path, "wb") as f:
            while True:
                b = r.read(1 << 20)
                if not b:
                    break
                f.write(b)
    print(name, os.path.getsize(path), "bytes", flush=True)
    opener = gzip.open if open(path, "rb").read(2) == b"\x1f\x8b" else open
    with opener(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def ascii_name(s):
    cyr = dict(zip("абвгдежзийклмнопрстуфхцчшщъьюя",
                   "a b v g d e zh z i y k l m n o p r s t u f h ts ch sh sht a y yu ya".split()))
    out = "".join(cyr.get(c.lower(), c).upper() if c.lower() in cyr else c for c in s or "")
    for a, b in (("ø", "o"), ("Ø", "O"), ("æ", "ae"), ("Æ", "AE"), ("ß", "ss"), ("ł", "l"), ("Ł", "L"), ("đ", "d"), ("Đ", "D")):
        out = out.replace(a, b)
    try:   # Georgian, Turkish dotless i, Japanese, Chinese... -> Latin
        from unidecode import unidecode
        out = unidecode(out)
    except ImportError:
        pass
    out = unicodedata.normalize("NFKD", out).encode("ascii", "ignore").decode()
    return " ".join(out.upper().split())


def lines(geom):
    if geom["type"] == "LineString":
        return [geom["coordinates"]]
    if geom["type"] == "MultiLineString":
        return geom["coordinates"]
    if geom["type"] == "Polygon":
        return [geom["coordinates"][0]]
    return []


def area_ids(props):
    return [a.get("properties", {}).get("id") or a.get("id") for a in props.get("skiAreas", [])]


def main():
    areas = fetch("ski_areas.geojson")["features"]
    keep = {}
    world = {}
    for a in areas:
        p = a["properties"]
        g = a["geometry"]
        if g is None or g["type"] not in ("Point", "Polygon", "MultiPolygon"):
            continue
        if g["type"] == "Point":
            lon, lat = g["coordinates"]
        else:
            ring = g["coordinates"][0] if g["type"] == "Polygon" else g["coordinates"][0][0]
            lon = sum(c[0] for c in ring) / len(ring); lat = sum(c[1] for c in ring) / len(ring)
        txt = json.dumps(p.get("location") or p.get("places") or "")
        m = re.search(r'"iso3166_1Alpha2"\s*:\s*"([A-Z]{2})"', txt)
        cc = m.group(1) if m else ""
        if not cc:
            for c, (s0, n0, w0, e0) in BBOX.items():
                if s0 <= lat <= n0 and w0 <= lon <= e0:
                    cc = c
        if "BANSKO" in ascii_name(p.get("name") or "") and not keep:
            print("sample ski area properties:", json.dumps(p)[:800], flush=True)
        web = ""
        for w in (p.get("websites") or []):
            if isinstance(w, str) and w.startswith("http"): web = w; break
        if cc not in COUNTRIES:
            world[p["id"]] = {"id": p["id"], "name": ascii_name((p.get("name") or "").split(",")[0].split(";")[0]),
                              "lat": round(lat, 4), "lon": round(lon, 4), "country": cc, "runs": 0, "lifts": 0, "web": web, "r": [], "l": []}
            continue
        keep[p["id"]] = {"id": p["id"], "name": ascii_name((p.get("name") or "SKI AREA").split(",")[0].split(";")[0]), "lat": round(lat, 5),
                         "lon": round(lon, 5), "country": cc, "r": [], "l": [], "web": web}
    print("ski areas kept", len(keep), flush=True)
    for kind, key in (("runs.geojson", "r"), ("lifts.geojson", "l")):
        for f in fetch(kind)["features"]:
            p = f["properties"]
            if key == "r" and "downhill" not in (p.get("uses") or []):
                continue
            wids = [i for i in area_ids(p) if i in world]
            for i in wids:
                world[i]["runs" if key == "r" else "lifts"] += 1
            ids = [i for i in area_ids(p) if i in keep]
            if not ids and not wids:
                continue
            name = ascii_name(p.get("name") or p.get("ref") or "")
            sub = p.get("difficulty") or "" if key == "r" else p.get("liftType") or ""
            # extras: seats per chair/cabin (o), OSM status when not operating (s), bubble/heated (b/h), grooming (g)
            meta = {}
            st = p.get("status")
            if st and st != "operating": meta["s"] = st
            if key == "l":
                occ = p.get("occupancy")
                if isinstance(occ, (int, float)) and occ > 0: meta["o"] = int(occ)
                if p.get("bubble"): meta["b"] = 1
                if p.get("heating"): meta["h"] = 1
                if p.get("detachable"): meta["d"] = 1
            elif p.get("grooming"):
                meta["g"] = str(p.get("grooming"))[:12]
            for ln in lines(f["geometry"]):
                flat = [round(v, 5) for c in ln for v in (c[1], c[0])]
                ele = [round(c[2]) for c in ln] if all(len(c) > 2 and c[2] is not None for c in ln) else None
                for i in ids:
                    keep[i][key].append([name, sub, flat, ele, meta])
                for i in wids:
                    world[i][key].append([name, sub, flat, ele, meta])
    out = os.path.join(ROOT, "android-bridge", "app", "src", "main", "assets", "resorts")
    os.makedirs(out, exist_ok=True)
    index = []
    for a in keep.values():
        if not a["r"] and not a["l"]:
            continue
        safe = re.sub(r"[^A-Za-z0-9]", "", a["id"])[:40]
        with open(os.path.join(out, safe + ".json"), "w") as f:
            json.dump({"r": [x[:3] + ([x[4]] if x[4] else []) for x in a["r"]], "l": [x[:3] + ([x[4]] if x[4] else []) for x in a["l"]]}, f, separators=(",", ":"))
        index.append({"id": safe, "name": a["name"], "lat": a["lat"], "lon": a["lon"], "country": a["country"],
                      "runs": len(a["r"]), "lifts": len(a["l"]), **({"web": a["web"]} if a["web"] else {})})
        # Overpass-shaped cache for the watch renderer
        for wname, wid in WATCH.items():
            if wname.upper() in a["name"]:
                els = []
                for n, d, flat, ele, _m in a["r"]:
                    els.append({"type": "way", "tags": {"piste:type": "downhill", "piste:difficulty": d, "name": n},
                                "ele": ele, "geometry": [{"lat": flat[i], "lon": flat[i + 1]} for i in range(0, len(flat), 2)]})
                for n, t, flat, ele, _m in a["l"]:
                    els.append({"type": "way", "tags": {"aerialway": t, "name": n},
                                "ele": ele, "geometry": [{"lat": flat[i], "lon": flat[i + 1]} for i in range(0, len(flat), 2)]})
                cdir = os.path.join(ROOT, "tools", "osm-cache"); os.makedirs(cdir, exist_ok=True)
                with open(os.path.join(cdir, "resort%d.json" % wid), "w") as f:
                    json.dump({"elements": els}, f, separators=(",", ":"))
                print("watch cache", wname, len(els), flush=True)
    index.sort(key=lambda x: x["name"])
    # Rest of the world: only named areas with at least one lift or run
    wl = [w for w in world.values() if w["name"] and (w["runs"] or w["lifts"])]
    wl.sort(key=lambda x: x["name"])
    with open(os.path.join(out, "world.json"), "w") as f:
        json.dump([[re.sub(r"[^A-Za-z0-9]", "", w["id"])[:40], w["name"], w["lat"], w["lon"], w["country"], w["runs"], w["lifts"]] + ([w["web"]] if w.get("web") else []) for w in wl],
                  f, separators=(",", ":"))
    print("world index", len(wl), flush=True)
    # Piste maps for the rest of the world: one file each, published to the world-data branch (the app downloads on first open)
    wout = os.path.join(ROOT, "world-out"); os.makedirs(wout, exist_ok=True)
    for w in wl:
        safe = re.sub(r"[^A-Za-z0-9]", "", w["id"])[:40]
        with open(os.path.join(wout, safe + ".json"), "w") as f:
            json.dump({"r": [x[:3] + ([x[4]] if x[4] else []) for x in w["r"]], "l": [x[:3] + ([x[4]] if x[4] else []) for x in w["l"]]}, f, separators=(",", ":"))
    print("world maps", len(wl), "bytes", sum(os.path.getsize(os.path.join(wout, f)) for f in os.listdir(wout)), flush=True)
    with open(os.path.join(out, "index.json"), "w") as f:
        json.dump(index, f, indent=0)
    total = sum(os.path.getsize(os.path.join(out, f)) for f in os.listdir(out))
    print("resorts written", len(index), "bytes", total, flush=True)


if __name__ == "__main__":
    main()
