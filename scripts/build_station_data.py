"""Convert the korea-mcp `data/subway.json` (built from OpenStreetMap, ODbL)
into the compact asset used by the app.

usage: python3 scripts/build_station_data.py <korea-mcp/data/subway.json> app/src/main/assets/subway.json
"""
import json
import sys

SHORT = {
    "arex": "공항", "gyeongui": "경의중앙", "gyeongchun": "경춘", "suin": "수인분당",
    "shinbundang": "신분당", "gyeonggang": "경강", "seohae": "서해", "gtx-a": "GTX-A",
    "incheon1": "인천1", "incheon2": "인천2", "ui-sinseol": "우이신설", "sillim": "신림",
    "gimpo": "김포", "yongin": "용인", "uijeongbu": "의정부", "maglev": "자기부상",
}

src, dst = sys.argv[1], sys.argv[2]
d = json.load(open(src, encoding="utf-8"))
lines = [
    {"id": l["id"], "name": l["ko"], "short": SHORT.get(l["id"], l["id"]),
     "color": l.get("colour") or "#888888"}
    for l in d["lines"]
]
stations = sorted(d["stations"], key=lambda s: s["ko"])
index = {s["ko"]: i for i, s in enumerate(stations)}
out_st = [
    {"n": s["ko"], "la": round(s["lat"], 6), "lo": round(s["lon"], 6), "l": s["lines"]}
    for s in stations
]
seen, edges = set(), []
for e in d["edges"]:
    if e.get("express"):
        continue  # express services skip stations; local stops only
    key = (index[e["from"]], index[e["to"]], e["line"])
    if key not in seen:
        seen.add(key)
        edges.append(list(key))
json.dump(
    {"source": d.get("source"), "generatedAt": d.get("generatedAt"),
     "lines": lines, "stations": out_st, "edges": edges},
    open(dst, "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"),
)
print(len(lines), "lines,", len(out_st), "stations,", len(edges), "edges")
