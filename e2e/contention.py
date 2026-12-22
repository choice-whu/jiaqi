"""Small concurrency check for an isolated local instance, with all external access off."""
import concurrent.futures as cf
import os,time,requests,uuid,datetime,statistics
url=os.getenv("BASE_URL","http://127.0.0.1:8080").rstrip("/")+"/api/v2/"
def key():return str(uuid.uuid4())
def guest():
    s=requests.Session()
    s.headers.update({"X-Jiaqi":"1"})
    r=s.get(url+"config",timeout=10)
    r.raise_for_status()
    return s
def post(s,path,data,k,rev=None):
    h={"Idempotency-Key":k}
    if rev:h["If-Match"]=f'"{rev}"'
    return s.post(url+path,json=data,headers=h,timeout=12)
today=datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).date()
date=str(today+datetime.timedelta(days=1))
req={"brief":{"departAt":date+"T12:00+08:00","latestArrival":date+"T21:00+08:00","area":"东湖听涛","budget":{"amountFen":20000}}}
s=guest()
k=key()
with cf.ThreadPoolExecutor(max_workers=4) as pool:
    trials=list(pool.map(lambda i:post(s,"outings",req,k),range(4)))
    assert [r.status_code for r in trials]==[202]*4
    assert len({r.json()["outingId"] for r in trials})==1
    path="outings/"+trials[0].json()["outingId"]
    races=list(pool.map(lambda i:post(s,path+"/jobs",{"type":"REPLAN"},key(),1),range(2)))
    assert sorted(r.status_code for r in races)==[202,412]
    assert s.delete(url+path,headers={"If-Match":'"2"',"Idempotency-Key":key()},timeout=10).ok
    def measure(i):
        owner=guest()
        start=time.monotonic()
        r=post(owner,"outings",req,key())
        r.raise_for_status()
        create=time.monotonic()-start
        while time.monotonic()-start<20:
            time.sleep(.25)
            state=owner.get(url+"jobs/"+r.json()["jobId"],timeout=10).json()
            if state["state"]=="SUCCEEDED":
                assert state["outcome"]=="NEEDS_VERIFICATION"
                elapsed=time.monotonic()-start
                assert owner.delete(url+"outings/"+r.json()["outingId"],headers={"If-Match":'"1"',"Idempotency-Key":key()},timeout=10).ok
                return create,elapsed
        raise AssertionError("missing result")
    values=list(pool.map(measure,range(8)))
    print("PASS duplicate keys 4:1, two simultaneous edits 202/412, deletion during work")
    print("8 warm submissions at concurrency 4, max (nearest-rank P95) seconds", [round(max(t),3) for t in zip(*values)])
