"""Exercise actual encoder and PostgreSQL/API lifecycle with disposable owners."""
from providers import request
import os

import requests


def check_index(owner_id, count):
    if not os.getenv("VERIFY_MEMORY_DB"):
        return
    import psycopg
    with psycopg.connect() as cn:
        rows = cn.execute("SELECT tag, length(vector_data) FROM jq_preference_embedding WHERE owner_id=%s", (owner_id,)).fetchall()
        assert len(rows) == count and all(r[1] == 2732 for r in rows), "unexpected persisted embeddings"
    print("verified index row count", count)


def test():
    owner, other = requests.Session(), requests.Session()
    cfg = request(owner, "config")
    assert cfg["semanticMemory"]
    request(other, "config")

    def preview(s, **brief):
        return request(s, "me/memory-preview", dict(brief=brief, allowMemory=True))

    def recall(s, **brief):
        return preview(s, **brief)["memoryMatches"]

    def denied(s, allow):
        res = s.post(os.environ["BASE_URL"].rstrip("/") + "/api/v2/me/memory-preview",
                     json=dict(brief={}, allowMemory=allow), headers={"X-Jiaqi":"1"}, timeout=12)
        assert res.status_code == 422, res.status_code

    try:
        for s in [owner, other]:
            request(s, "me/consents", dict(memory=True), "PUT")
        path = "me/preferences/"
        request(owner, path + "pastime", dict(content="我爱拿着相机记录风景"), "PUT")
        request(owner, path + "avoid", dict(content="我不喜欢逛书店读书看小说"), "PUT")
        assert not recall(other)
        denied(owner, False)
        matches = recall(owner, note="出门想拍些风景")
        assert [(m["type"], m["retrieval"], m["source"]) for m in matches] == [("拍照", "BGE", "OWNER")], matches
        check_index(cfg["ownerId"], 1)
        assert not recall(owner, exclude=["拍照"])
        assert recall(owner)[0]["type"] == "拍照"
        request(owner, path + "pastime", dict(content="想在安静的地方翻几页小说"), "PUT")
        assert recall(owner)[0]["type"] == "书店"
        check_index(cfg["ownerId"], 1)
        request(owner, "me/consents", dict(memory=False), "PUT")
        denied(owner, True)
        check_index(cfg["ownerId"], 0)
        request(owner, "me/consents", dict(memory=True), "PUT")
        assert recall(owner)[0]["type"] == "书店"
        check_index(cfg["ownerId"], 1)
        request(owner, path + "pastime", method="DELETE")
        assert not recall(owner)
        check_index(cfg["ownerId"], 0)
        request(owner, path + "activity0", dict(content="尽量避开咖啡"), "PUT")
        assert preview(owner)["memoryAvoid"] == ["咖啡"]
        print("PASS semantic retrieval, isolation, consent, exclusions, replacement, revocation, deletion")
    finally:
        for s in [owner, other]:
            request(s, "me", dict(confirm=True), "DELETE")


if __name__ == "__main__":
    test()
