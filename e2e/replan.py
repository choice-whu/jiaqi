"""Exercise a real replan with keys or verify refusal on an unconfigured CI server."""
import datetime as dt
import os
import time
import requests
from providers import live, request


def check():
    client = requests.Session()
    cfg = request(client, "config")
    try:
        if all(cfg["providers"][k] for k in ["map", "model", "web"]):
            os.environ["REAL_REPLAN"] = "1"
            return live()
        day = dt.date.fromisoformat(cfg["serverTime"][:10]) + dt.timedelta(days=1)
        brief = dict(area="江汉路", departAt=f"{day}T12:00+08:00", latestArrival=f"{day}T17:00+08:00",
                     budget=dict(amountFen=20000), count=2)
        permissions = dict(map=True, model=True, web=True)
        job = request(client, "outings", dict(brief=brief, permissions=permissions))
        path = "outings/" + job["outingId"]
        for iteration in range(2):
            if iteration:
                client.headers["If-Match"] = '"1"'
                job = request(client, path + "/jobs", dict(type="REPLAN", brief=dict(count=1)))
                del client.headers["If-Match"]
            deadline = time.monotonic() + 22
            while time.monotonic() < deadline:
                row = request(client, "jobs/" + job["jobId"])
                if row["state"] not in ("RUNNING","QUEUED"):
                    break
                time.sleep(.5)
            assert row["state"] == "FAILED" and row["outcome"] == "NOT_CONFIGURED", row["state"]
            assert not row.get("candidates") and not row.get("tools")
            assert not request(client,path).get("activePlanId")
        print("PASS missing credentials reject initial planning and replan, no tools or versions")
    finally:
        request(client, "me", dict(confirm=True), "DELETE")


if __name__ == "__main__":
    check()
