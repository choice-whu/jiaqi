"""Opt-in live API evaluation. Requires real chat completions and official web access."""
import datetime as dt
import json
import os
import time
import uuid
import requests

url = os.environ["BASE_URL"].rstrip("/") + "/api/v2/"
client = requests.Session()
client.headers["X-Jiaqi"] = "1"


def call(path, body=None, method=None):
    response = client.request(method or ("GET" if body is None else "POST"), url + path,
                              json=body, timeout=15, headers={"Idempotency-Key": str(uuid.uuid4())})
    response.raise_for_status()
    return response.json()


cfg = call("config")
day = dt.date.fromisoformat(cfg["serverTime"][:10]) + dt.timedelta(days=1)
if day.weekday() == 0:
    day += dt.timedelta(days=1)
start = time.monotonic()
try:
    job = call("outings", dict(brief=dict(area="东湖听涛", count=1, must=["d4"], preferences=["看展"],
               note="想去湖北美术馆看展，核实营业及预约", budget=dict(amountFen=10000),
               departAt=f"{day}T10:00+08:00", latestArrival=f"{day}T17:00+08:00"),
               permissions=dict(map=True, web=True, model=True, weather=True)))
    while True:
        row = call("jobs/" + job["jobId"])
        if row["state"] not in ("RUNNING", "QUEUED"):
            break
        assert time.monotonic() - start < 53
        time.sleep(.7)
    print(row["state"], row.get("outcome"), "elapsed", round(time.monotonic()-start, 2))
    print("trace", json.dumps(row.get("trace"), ensure_ascii=False))
    print("modelTokens", row.get("modelTokens"))
    print("tools", [(t["provider"], t["status"], t["errorCode"]) for t in row.get("tools", [])])
    assert row["state"] == "SUCCEEDED" and row["rounds"] <= 3
    plan = call("outings/" + job["outingId"] + "/plans/" + row["candidates"][0]["planId"])
    stop = plan["stops"][0]
    evidence = row["evidence"]["d4"]
    print("selected", stop["stopKey"], "sources", sorted({f["sourceRef"] for f in evidence}))
    print("warnings", row.get("warnings"))
    assert any(a["actor"] == "MODEL" for a in row["trace"]), "no valid model action"
    assert any(t["provider"] == "OFFICIAL" and t["status"] == "OK" for t in row["tools"])
    assert stop["stopKey"]=="d4" and evidence and stop["poiId"] and all(f["subjectId"] == stop["poiId"] for f in evidence)
    if any(f["conflict"] for f in evidence):
        assert any(a["tool"] == "verifyFact" for a in row["trace"])
    if any(f["selected"] and f["field"] == "closureNotice" and f["value"] for f in evidence):
        assert all(c["planId"] and all(s["stopKey"] != "d4" for s in call(
            "outings/" + job["outingId"] + "/plans/" + c["planId"])["stops"]) for c in row["candidates"])
        print("PASS automatic exclusion after closure notice")
    print("PASS live tools, cited facts and bounded decisions")
finally:
    call("me", {"confirm": True}, "DELETE")
