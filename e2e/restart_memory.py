"""Opt-in, local disposable PostgreSQL only. Exercise the same account across two JVMs."""
import contextlib
import os
from pathlib import Path
import subprocess
import time

import psycopg
import requests

from providers import request, base


@contextlib.contextmanager
def server():
    port = int(os.environ["PORT"])
    assert base == f"http://127.0.0.1:{port}/api/v2/"
    db = os.environ["PGDATABASE"]
    assert db.startswith("jq_") and os.environ["PGHOST"] == "127.0.0.1"
    env = dict(os.environ, SERVER_ADDRESS="127.0.0.1", COOKIE_SECURE="false", JIAQI_ROLE="all",
               DB_URL=f"jdbc:postgresql://127.0.0.1:{os.environ['PGPORT']}/{db}",
               DB_USER=os.environ["PGUSER"], DB_PASSWORD=os.environ["PGPASSWORD"])
    jar = Path("server/target/jiaqi-1.0.0.jar")
    with open("artifacts/memory-restart-server.log", "ab") as log:
        process = subprocess.Popen(["java", "-jar", str(jar)], env=env, stdout=log,
                                   stderr=subprocess.STDOUT, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            for _ in range(90):
                assert process.poll() is None
                try:
                    if requests.get(f"http://127.0.0.1:{port}/actuator/health", timeout=1).ok:
                        yield
                        return
                except requests.ConnectionError:
                    pass
                time.sleep(.5)
            raise TimeoutError("service startup")
        finally:
            process.terminate()
            process.wait(timeout=12)


def index_version(uid):
    with psycopg.connect() as conn:
        return conn.execute("SELECT xmin::text FROM jq_preference_embedding WHERE owner_id=%s",
                            (uid,)).fetchall()


if __name__ == "__main__":
    client = requests.Session()
    with server():
        config = request(client, "config")
        request(client, "me/consents", dict(memory=True), "PUT")
        request(client, "me/preferences/book", dict(content="想在安静的地方翻几页小说"), "PUT")
        request(client, "me/preferences/defaultWalk", dict(content="单段步行上限17分钟"), "PUT")
        request(client, "me/preferences/defaultBudget", dict(content="总预算320元"), "PUT")
        request(client, "me/preferences/defaultIndoor", dict(content="只选室内"), "PUT")
        request(client, "me/preferences/defaultCount", dict(content="安排3站"), "PUT")
        request(client, "me/preferences/defaultModes", dict(content="步行和公交"), "PUT")
        preview = request(client, "me/memory-preview", dict(brief={}, allowMemory=True))
        assert preview["memoryMatches"][0]["type"] == "书店"
        assert len(preview["memoryDefaults"]) == 5
        uid = config["ownerId"]
        version = index_version(uid)
        assert len(version) == 1
    with server():
        try:
            assert request(client, "config")["ownerId"] == uid
            options = request(client, "me/memory-preview", dict(brief=dict(note="今天想看小说"), allowMemory=True))
            b = options["brief"]
            assert b["maxWalkMinutesPerLeg"] == 17 and b["budget"]["amountFen"] == 32000
            assert b["count"] == 3 and b["indoor"] and b["modes"] == ["WALK","TRANSIT"]
            once = dict(indoor=False, maxWalkMinutesPerLeg=42, count=2, modes=["WALK"], budget=dict(unlimited=True))
            assert request(client, "me/memory-preview", dict(brief=once,allowMemory=True))["brief"] == once
            request(client, "me/preferences/defaultWalk", method="DELETE")
            assert "maxWalkMinutesPerLeg" not in request(client, "me/memory-preview", dict(brief={},allowMemory=True))["brief"]
            print("PASS 5 persisted preferences, trip overrides, deletion")
            match = options["memoryMatches"][0]
            assert match["type"] == "书店" and match["retrieval"] == "BGE"
            assert index_version(uid) == version, "index rewritten instead of reused"
        finally:
            request(client, "me", dict(confirm=True), "DELETE")
        assert not index_version(uid)
        print("PASS JVM restart, restored session, same persisted vector, account erasure")
