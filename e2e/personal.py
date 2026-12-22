"""Isolated HTTP integration test. Uses test inputs and explicit owner attestations only."""
import datetime as dt
import os, uuid, time
import requests

url=os.getenv("BASE_URL","http://127.0.0.1:8080").rstrip("/")+"/api/v2/"
def uid():return str(uuid.uuid4())
def call(path,body=None,status=200,key=None,rev=None,method=None,session=None):
    h={"X-Jiaqi":"1","Idempotency-Key":key or uid()}
    if rev:h["If-Match"]=f'"{rev}"'
    r=(session or a).request(method or ("POST" if body is not None else "GET"),url+path,headers=h,json=body,timeout=15)
    assert r.status_code==status,(path,r.status_code,r.text[:250])
    return r.json() if "json" in r.headers.get("Content-Type","") else r.text
a=requests.Session()
b=requests.Session()
c=call("config")
assert c["ownerId"]!=call("config",session=b)["ownerId"]
zone=dt.timezone(dt.timedelta(hours=8))
now=lambda:dt.datetime.now(zone).replace(microsecond=0)
start=now()+dt.timedelta(minutes=10)
if not (8<=start.hour<20):raise SystemExit("Execute 08:00–19:49 Asia/Shanghai for same-day execution test")
brief=dict(area="江汉路",scope="ACTIVITY_ONLY",partySize=2,departAt=start.isoformat(),latestArrival=(start+dt.timedelta(hours=3)).isoformat(),budget=dict(amountFen=30000,includeTransport=True),count=2)
req=dict(brief=brief,submit=True,permissions={"weather":bool(os.getenv("LIVE_WEATHER"))})
key=uid()
j=call("outings",req,202,key)
assert call("outings",req,202,key)==j
call("outings",{},409,key)
out="outings/"+j["outingId"]
job="jobs/"+j["jobId"]
call(out,status=404,session=b)
call(job+"/events",status=404,session=b)
for _ in range(100):
    row=call(job)
    if row["state"] not in ("QUEUED","RUNNING"):break
    time.sleep(.5)
print(row["state"],row.get("outcome"),[(t["provider"],t["status"]) for t in row.get("tools",[])])
assert row["state"]=="SUCCEEDED" and "VALIDATE" in call(job+"/events"),row
p=call(out+"/plans/"+row["candidates"][0]["planId"])
assert p["validation"]=="UNKNOWN"
call(out+"/adopt",dict(planId=p["planId"]),422,rev=1)
verified=call(out+"/verify",dict(planId=p["planId"],confirmed=True,costs={s["stopKey"]:s["costFen"] for s in p["stops"]},legs=[dict(mode="WALK",minutes=10)]),rev=1)
pid=verified["planId"]
assert verified["validation"]=="PASS"
key=uid()
a1=call(out+"/adopt",dict(planId=pid),rev=1,key=key)
assert call(out+"/adopt",dict(planId=pid),rev=1,key=key)==a1
call(out+"/adopt",dict(planId=pid),412,rev=1)
rev=2
def event(action,**more):
    global rev
    data=dict(planId=pid,actualAt=now().isoformat(),eventId=uid(),**more)
    if action:data["action"]=action
    resp=call(out+("/events" if action else "/expenses"),data,rev=rev)
    rev=resp["revision"]
    return resp
event("START")
for s in p["stops"]:
    k=s["stopKey"]
    event("ARRIVED",stopKey=k)
    event(None,itemId=k,amountFen=s["costFen"])
    event("LEFT",stopKey=k)
assert event("COMPLETED")["state"]=="COMPLETED"
assert len(call(out+"/feedback",dict(rating=4),rev=rev)["feedback"])==1
call(out,{},rev=rev,method="DELETE")
call(out,status=404)
call(job,status=404)
print("PASS owner isolation, replay, SSE, attestation, adoption, expenses, completion, feedback, erase")
