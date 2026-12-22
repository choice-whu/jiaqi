"""Exercise the review scheduler and actual-event ledger against a disposable API account."""
import datetime as dt
import os
import time
import uuid

import requests

base = os.environ["BASE_URL"].rstrip("/") + "/api/v2/"
client = requests.Session()
client.headers["X-Jiaqi"] = "1"
rev = 1


def uid():
    return str(uuid.uuid4())


def call(path, data=None, method=None):
    global rev
    h = {"Idempotency-Key": uid(), "If-Match": f'"{rev}"'}
    r = client.request(method or ("GET" if data is None else "POST"), base + path,
                       json=data, headers=h, timeout=15)
    assert r.ok, (path, r.status_code, r.text[:240])
    result = r.json()
    if isinstance(result, dict) and "revision" in result:
        rev = result["revision"]
    return result


def wait(job):
    for _ in range(100):
        row = call("jobs/" + job)
        if row["state"] == "SUCCEEDED":
            return row
        assert row["state"] in ("QUEUED", "RUNNING"), row["state"]
        time.sleep(.5)
    raise TimeoutError("planning")


cfg = call("config")
now = dt.datetime.fromisoformat(cfg["serverTime"])
# 110 minutes of visits + two 6-minute transfers + 6 minutes to departure.
# Reserve at least 150 minutes before the earliest visit window closes at 21:00.
if now.hour < 8 or now + dt.timedelta(minutes=150) > now.replace(hour=21, minute=0, second=0):
    raise SystemExit("Run during Wuhan daytime 08:00-18:29")
try:
    call("me/consents", dict(backgroundReview=True, memory=True), "PUT")
    call("me/preferences/favorite", dict(content="散步"), "PUT")
    job = call("outings", dict(brief=dict(area="江汉路", count=3, must=["j1", "j2", "j3"],
               budget=dict(amountFen=50000), departAt=(now + dt.timedelta(minutes=6)).isoformat(),
               latestArrival=now.replace(hour=22, minute=0).isoformat()),
               permissions=dict(backgroundReview=True, memory=True)))
    path = "outings/" + job["outingId"]
    result = wait(job["jobId"])
    plan = call(path + "/plans/" + result["candidates"][0]["planId"])
    assert plan["memoryMatches"][0]["type"] == "散步"
    keys = [s["stopKey"] for s in plan["stops"]]
    a, b, c = keys
    verified = call(path + "/verify", dict(planId=plan["planId"], confirmed=True,
                    costs={k: 1000 for k in keys}, legs=[dict(mode="WALK", minutes=6)] * 2,
                    locations={a: dict(name="本人核实的入口", address="测试行程本人指定入口")}))
    assert "lng" not in verified["stops"][0] and "lat" not in verified["stops"][0]
    pid = verified["planId"]
    call(path + "/adopt", dict(planId=pid))

    def record(action, stop=None, kind=None, amount=None):
        body = dict(eventId=uid(), planId=pid, actualAt=dt.datetime.now(now.tzinfo).isoformat())
        if action:
            return call(path + "/events", dict(body, action=action, stopKey=stop))
        return call(path + "/expenses", dict(body, kind=kind, itemId=stop, amountFen=amount))

    record(None, b, "PREPAID", 1000)
    record(None, b, "REFUND", 400)
    record("START")
    record("ARRIVED", a)
    record("LEFT", a)
    row = record("SKIPPED", b)
    assert row["needsAttention"]
    for _ in range(32):
        current = call(path)
        if current["job"]["id"] != job["jobId"]:
            break
        time.sleep(1)
    assert current["job"]["id"] != job["jobId"], "background review did not run"
    reviewed = wait(current["job"]["id"])
    suggestion = call(path + "/plans/" + reviewed["candidates"][0]["planId"])
    assert suggestion["parentId"] == pid and call(path)["activePlanId"] == pid
    assert suggestion["stops"][0]["completed"] and suggestion["stops"][1]["skipped"]
    assert suggestion["stops"][1]["costFen"] == 600
    assert [(leg["from"], leg["to"]) for leg in suggestion["legs"]] == [(a, c)]
    assert suggestion["legs"][0]["seconds"] is None
    assert suggestion["slackMinutes"] is None
    call("me/consents", dict(memory=False), "PUT")
    j = call(path + "/jobs", dict(type="REPLAN", basePlanId=pid, delayMinutes=20))
    replanned = wait(j["jobId"])
    p = call(path + "/plans/" + replanned["candidates"][0]["planId"])
    assert not p.get("memoryMatches") and any("20" in i for i in p["impacts"])
    print("PASS consented recall, corrected identity, refund, skip, background review, A→C, pending version, delay, revocation")
finally:
    call("me", dict(confirm=True), "DELETE")
