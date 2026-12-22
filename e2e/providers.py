"""Real HTTP only. Tests fail if the configured provider returns no usable results."""
import datetime as dt
import os
import time
import uuid

import requests

base = os.environ["BASE_URL"].rstrip("/") + "/api/v2/"


def request(session, path, data=None, method=None):
    res = session.request(
        method or ("POST" if data is not None else "GET"), base + path,
        json=data, headers={"X-Jiaqi": "1", "Idempotency-Key": str(uuid.uuid4())}, timeout=20)
    assert res.ok, (path, res.status_code)
    return res.json()


def plan(session, cfg, brief, permissions):
    day = dt.date.fromisoformat(cfg["serverTime"][:10]) + dt.timedelta(days=1)
    if day.weekday() == 0:
        day += dt.timedelta(days=1)
    args = dict(area="江汉路", count=2, budget=dict(amountFen=50000),
                maxWalkMinutesPerLeg=60, modes=["WALK"],
                departAt=f"{day}T10:00+08:00", latestArrival=f"{day}T18:00+08:00")
    args.update(brief)
    started = time.monotonic()
    job = request(session, "outings", dict(brief=args, permissions=permissions))
    return wait_plans(session, job, started)


def wait_plans(session, job, started):
    while True:
        row = request(session, "jobs/" + job["jobId"])
        if row["state"] not in ("RUNNING", "QUEUED"):
            break
        assert time.monotonic() - started < 55
        time.sleep(.65)
    print(row["state"], row.get("outcome"), round(time.monotonic() - started, 2), row.get("usage"))
    print("tools", [(t["provider"], t["status"], t.get("errorCode"), t.get("resultCount"),t.get("placeName")) for t in row.get("tools") or []])
    print("decisions", [(a["actor"], a["tool"], a.get("subject"), a["observation"]) for a in row.get("trace") or []])
    assert row["state"] == "SUCCEEDED" and row["rounds"] <= 3
    plans = [request(session, "outings/" + job["outingId"] + "/plans/" + p["planId"])
             for p in row.get("candidates", [])]
    assert plans
    row["outingId"] = job["outingId"]
    return row, plans


def live():
    s = requests.Session()
    cfg = request(s, "config")
    print("providers", cfg["mapProvider"], cfg["searchProvider"])
    try:
        jianghan = os.environ.get("PROVIDER_DISTRICT") == "江汉路"
        area, key, museum = ("江汉路", "j5", "江汉关博物馆") if jianghan else ("东湖听涛", "d3", "湖北省博物馆")
        row, plans = plan(s, cfg, dict(area=area, must=[key], preferences=["咖啡"], note=museum + "看展，查营业时间，附近喝咖啡"),
                          dict(map=True, web=True, model=True, weather=True))
        for p in plans:
            print([(v["name"], v["coordinateSystem"], v["estimated"]) for v in p["stops"]],
                  [(v["mode"], v["seconds"], v["source"]) for v in p["legs"]])
            print("evidence", [(v["name"],sorted({(f["sourceType"], f["field"]) for f in v.get("evidence") or []})) for v in p["stops"]])
            for v in p["stops"]:
                assert all(f["subjectId"] == v["poiId"] for f in v.get("evidence") or [])
        assert cfg["mapProvider"] == "AMAP" and cfg["modelProvider"] == "DEEPSEEK"
        assert cfg["searchProvider"] == "BRAVE"
        assert row["usage"].get("AMAP", 0) > 0
        assert all(all(not v["estimated"] for v in p["stops"]) and
                   all(v["seconds"] > 0 and v["verified"] and not v["walkEstimated"]
                       and "高德" in v["source"] for v in p["legs"]) for p in plans)
        assert any(any(v["type"] == "咖啡" for v in p["stops"]) for p in plans)
        results = [t for t in row["tools"] if t["provider"] == cfg["searchProvider"] and
                   t["subject"] == key and t["status"] == "OK"]
        assert results, "no successful search for required venue"
        if jianghan and not results[0].get("resultCount"):
            assert any("没有找到相关网页" in w for w in row["warnings"])
            assert all("杜甫" not in link["title"] for p in plans for link in p.get("links") or [])
            print("PASS no relevant result, explicit warning and no unrelated poetry")
        else:
            assert results[0].get("resultCount", 0) > 0
        if any(t.get("errorCode") == "TLS_FAILURE" for t in row["tools"]):
            assert any("证书校验失败" in w for w in row["warnings"])
            print("PASS rejected certificate, explicit warning")
        assert any(a["actor"] == "MODEL" for a in row["trace"])
        assert any(t["provider"] == "OFFICIAL" and t["status"] == "OK" and t.get("evidenceIds")
                   for t in row["tools"]), "no verified official page facts"
        assert any(t["provider"] == "WEATHER" and t["status"] == "OK" for t in row["tools"])
        assert any(v["stopKey"] == key and any(f["sourceType"] == "OFFICIAL" for f in v.get("evidence") or []) for p in plans for v in p["stops"])
        assert all(p["validation"] == "UNKNOWN" for p in plans)
        print("PASS real POIs, walking matrix, internet search, model selection, verification boundary")
        if os.getenv("REAL_REPLAN"):
            # Change a draft without pretending to have manually confirmed a venue.
            route = "outings/" + row["outingId"]
            old = next(v for p in plans for v in p["stops"] if v["type"] == "咖啡" and not v["estimated"])
            s.headers["If-Match"] = '"1"'
            started = time.monotonic()
            job = request(s, route + "/jobs", dict(type="REPLAN", brief=dict(exclude=[old["stopKey"]]),
                          permissions=dict(map=True, web=True, model=True)))
            del s.headers["If-Match"]
            job["outingId"] = row["outingId"]
            new, alternatives = wait_plans(s, job, started)
            assert any(t["provider"] == "BRAVE" and t["status"] == "OK" for t in new["tools"])
            for alt in alternatives:
                assert key in {v["stopKey"] for v in alt["stops"]}
                assert old["poiId"] not in {v["poiId"] for v in alt["stops"]}
            replacement = next(p for p in alternatives if
                               any(v["type"] == "咖啡" and not v["estimated"] for v in p["stops"]) and
                               any((leg["seconds"] or 0) > 0 for leg in p["legs"]))
            print("updated routes", [(l["mode"],l["seconds"],l["source"]) for l in replacement["legs"]])
            assert all(l["verified"] and not l["walkEstimated"] and "高德" in l["source"] for l in replacement["legs"])
            assert not request(s, route).get("activePlanId")
            print("PASS real replan", old["name"], "→", next(v["name"] for v in replacement["stops"] if v["type"] == "咖啡"),
                  "mandatory venue retained, Brave checked again, no automatic adoption")
    finally:
        request(s, "me", {"confirm": True}, "DELETE")


if __name__ == "__main__":
    live()
