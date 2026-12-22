"""Refresh public POIs only. No user addresses, cookies or account data are sent."""
import argparse
import heapq
import math
from collections import defaultdict
import json
from pathlib import Path
import time

import requests

CENTERS = {
    "江汉路": (30.582, 114.284),
    "东湖听涛": (30.568, 114.364),
    "光谷广场": (30.506, 114.401),
    "楚河汉街": (30.559, 114.335),
}
api = "https://maps.mail.ru/osm/tools/overpass/api/interpreter"


def distance(a, b):
    return math.hypot((a[0] - b[0]) * 96000, (a[1] - b[1]) * 111000)


def walking_table(roads, places):
    # Route over shared OSM node IDs. Crossing lines with no shared node do not connect.
    graph = defaultdict(dict)
    coords = {}
    for way in roads["elements"]:
        tags = way.get("tags", {})
        if tags.get("highway") not in {"pedestrian", "footway", "path", "steps", "residential",
                                       "living_street", "service", "unclassified", "tertiary",
                                       "secondary", "primary", "cycleway"} or tags.get("area") == "yes":
            continue
        if tags.get("access") in {"private", "no", "customers", "permit"} or tags.get("foot") in {"no", "private"}:
            continue
        if tags.get("highway") in {"cycleway", "primary", "secondary", "tertiary"} and (
                tags.get("foot") not in {"yes", "designated"} and tags.get("sidewalk") not in {"both", "left", "right", "yes"}):
            continue
        if tags.get("service") in {"driveway", "parking_aisle"}:
            continue
        nodes = way["nodes"]
        for key, point in zip(nodes, way["geometry"], strict=True):
            coords[key] = (point["lon"], point["lat"])
        for a, b in zip(nodes, nodes[1:]):
            meters = distance(coords[a], coords[b])
            if meters > 500:
                continue
            if tags.get("oneway:foot") != "-1":
                graph[a][b] = meters
            if tags.get("oneway:foot") != "yes":
                graph[b][a] = meters
    anchors = {}
    points = {}
    for item in places["elements"]:
        point = item.get("center", item)
        xy = (point["lon"], point["lat"])
        gap, nearest = min((distance(coords[node], xy), node) for node in graph)
        if gap <= 100:
            key = f'OSM:{item["type"]}:{item["id"]}'
            anchors[key] = (nearest, gap)
            points[key] = xy
    routes = {}
    for key, (src, offset) in anchors.items():
        queue = [(offset, src)]
        best = {src: offset}
        while queue:
            cost, node = heapq.heappop(queue)
            if cost > best[node]:
                continue
            for other, length in graph[node].items():
                total = cost + length
                if total < best.get(other, math.inf):
                    best[other] = total
                    heapq.heappush(queue, (total, other))
        routes[key] = {k: math.ceil(best[dst] + gap) for k, (dst, gap) in anchors.items()
                       if k != key and dst in best and dst != src}
    if not any(routes.values()):
        raise ValueError("No connected pedestrian routes")
    return dict(source=roads["osm3s"]["timestamp_osm_base"], points=points, meters=routes,
                attribution="© OpenStreetMap contributors (ODbL)")


def streets(name, directory, radius):
    lat, lon = CENTERS[name]
    dy, dx = radius / 111000, radius / 96000
    query = (f'[out:json][timeout:24];way({lat-dy:.5f},{lon-dx:.5f},{lat+dy:.5f},{lon+dx:.5f})'
             '["highway"~"^(pedestrian|footway|path|steps|residential|living_street|service|unclassified|tertiary|secondary|primary|cycleway)$"]'
             '["area"!="yes"]["access"!~"^(private|no|customers|permit)$"]["foot"!~"^(private|no)$"];out geom;')
    res = requests.get(api, params={"data": query}, timeout=55,
                       headers={"User-Agent": "Jiaqi/2.1 (https://github.com/choice-whu/jiaqi)"})
    res.raise_for_status()
    save_routes(name, directory, res.json())


def save_routes(name, directory, roads):
    if roads.get("remark"):
        raise ValueError("Partial dataset")
    places = json.loads((directory / (name + ".json")).read_bytes())
    data = walking_table(roads, places)
    dest = directory / (name + ".walk.json")
    temporary = dest.with_suffix(".tmp")
    temporary.write_text(json.dumps(data, separators=(",", ":")), encoding="utf-8")
    temporary.replace(dest)
    print(name, data["source"], sum(map(len, data["meters"].values())), "directed walks", flush=True)


def refresh(name, directory):
    lat, lon = CENTERS[name]
    prefix = f"nwr(around:1500,{lat},{lon})"
    filters = ['["amenity"~"^(cafe|restaurant)$"]', '["tourism"~"^(museum|attraction|gallery)$"]',
               '["shop"="books"]', '["leisure"="park"]']
    q = "[out:json][timeout:9];(" + "".join(prefix + f + '["name"];' for f in filters) + ");out center 220;"
    res = requests.get(api, params={"data": q}, timeout=35,
                       headers={"User-Agent": "Jiaqi/2.1 (https://github.com/choice-whu/jiaqi)"})
    res.raise_for_status()
    data = res.json()
    if len(res.content) > 524288 or not data.get("elements") or data.get("remark"):
        raise ValueError("Incomplete response")
    source = data["osm3s"]["timestamp_osm_base"]
    directory.mkdir(parents=True, exist_ok=True)
    dest = directory / (name + ".json")
    temporary = dest.with_suffix(".tmp")
    temporary.write_bytes(res.content)
    temporary.replace(dest)
    print(name, source, len(data["elements"]), "© OpenStreetMap contributors (ODbL)", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--area", choices=list(CENTERS))
    parser.add_argument("--dir", type=Path, default=Path("artifacts/osm"))
    parser.add_argument("--walk", action="store_true", help="Also calculate walking distances on the public street graph")
    parser.add_argument("--walk-only", action="store_true", help="Reuse previously downloaded points")
    parser.add_argument("--radius", type=int, choices=[1500, 1800, 2200], default=2200)
    parser.add_argument("--endpoint", choices=["mail", "osm"], default="mail")
    args = parser.parse_args()
    if args.endpoint == "osm":
        api = "https://overpass-api.de/api/interpreter"
    errors = []
    for i, area in enumerate([args.area] if args.area else CENTERS):
        if i:
            time.sleep(3)
        try:
            if not args.walk_only:
                refresh(area, args.dir)
            if args.walk or args.walk_only:
                time.sleep(2)
                streets(area, args.dir, args.radius)
        except (KeyError, ValueError, OSError, requests.RequestException) as exc:
            print(area, type(exc).__name__, getattr(getattr(exc, 'response', None), 'status_code', ''), 'failed step left previous file intact', flush=True)
            errors.append(area)
    if errors:
        raise SystemExit(1)
