"""Run against the deployed origin. Reject a healthy v1 or missing providers."""
import os
import sys
import time
from urllib.parse import urlsplit

import requests
from providers import live, request


def verify():
    origin = os.environ["BASE_URL"].rstrip("/")
    parsed = urlsplit(origin)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
            or parsed.path or parsed.query or parsed.fragment):
        sys.exit("BLOCKED HTTPS origin required")
    # Only repeat idempotent readiness probes while the hosting platform wakes up.
    deadline = time.monotonic() + 155
    while True:
        health = requests.get(origin + "/actuator/health", timeout=95, allow_redirects=False)
        if health.status_code not in (502, 503, 504) or time.monotonic() >= deadline:
            break
        print("waiting for deployment", health.status_code)
        time.sleep(7)
    assert health.status_code == 200 and health.json()["status"] == "UP", health.status_code
    client = requests.Session()
    cfg = request(client, "config")
    try:
        assert cfg["apiVersion"] == 2
        assert all(cfg["providers"][k] for k in ["map", "model", "web", "weather"])
        assert cfg["semanticMemory"] and cfg["mapProvider"] == "AMAP"
        assert cfg["modelProvider"] == "DEEPSEEK" and cfg["searchProvider"] == "BRAVE"
        assert any(c.secure and c.name.startswith("__Host-") for c in client.cookies)
        request(client, "me/consents", dict(memory=True), "PUT")
        request(client, "me/preferences/pastime", dict(content="我爱拿着相机记录风景"), "PUT")
        request(client, "me/preferences/defaultWalk", dict(content="单段步行上限17分钟"), "PUT")
        result = request(client, "me/memory-preview", dict(brief={}, allowMemory=True))
        assert result["memoryMatches"][0]["retrieval"] == "BGE"
        assert result["brief"]["maxWalkMinutesPerLeg"] == 17
    finally:
        request(client, "me", {"confirm": True}, "DELETE")
    os.environ["REAL_REPLAN"] = "1"
    live()


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Run without -O so release assertions are enabled")
    try:
        verify()
    except (AssertionError, requests.RequestException, KeyError) as exc:
        message = str(exc) if isinstance(exc, AssertionError) else ""
        sys.exit(f"BLOCKED production checks failed: {type(exc).__name__} {message}")
