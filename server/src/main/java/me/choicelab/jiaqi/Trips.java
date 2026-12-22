package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Solver.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Trips {
  final Store db;

  Trips(Store db) {
    this.db = db;
  }

  static String str(JsonNode n, String key) {
    return n.path(key).asText(null);
  }

  static String oid(JsonNode o) {
    return str(o, "id");
  }

  static boolean ended(JsonNode o) {
    return Set.of("COMPLETED", "PARTIAL", "CANCELLED", "ARCHIVED").contains(str(o, "state"));
  }

  static void match(ObjectNode o, String etag) {
    if (etag == null) throw new Problem(428, "IF_MATCH", "缺少行程版本");
    if (!etag.equals("\"" + o.path("revision").asLong() + "\"")) {
      var e = new Problem(412, "REVISION_MISMATCH", "行程已更新，请核对最新安排后再操作");
      e.revision = o.path("revision").asLong();
      throw e;
    }
  }

  ObjectNode snapshot(ObjectNode o) {
    return (ObjectNode)
        db.one(
                "select payload from jq_brief_snapshot where outing_id=? and id=?",
                oid(o),
                str(o, "snapshotId"))
            .get("payload");
  }

  ObjectNode plan(String outing, String pid) {
    var p =
        db.one(
            "select payload,state,version from jq_plan_version where outing_id=? and id=?",
            outing,
            pid);
    return ((ObjectNode) p.get("payload"))
        .put("state", str(p, "state"))
        .put("version", p.path("version").asInt());
  }

  ObjectNode detail(ObjectNode o) {
    var data = o.deepCopy();
    String out = oid(o);
    data.put("outingId", out);
    data.remove("ownerId");
    var snap = snapshot(o);
    data.set("brief", snap.get("brief"));
    data.set("permissions", snap.get("permissions"));
    String active = str(o, "activePlanId");
    if (active != null) {
      data.set("active", plan(out, active));
      data.set(
          "reminders",
          JSON.valueToTree(
              db.rows(
                  "select id,kind,stop_key,due_at,state from jq_reminder where plan_id=? and"
                      + " state='PENDING' order by due_at",
                  active)));
    }
    data.set(
        "versions",
        JSON.valueToTree(
            db.rows(
                "select p.id,p.state,p.version,p.validation,j.id as job_id from jq_plan_version p"
                    + " join jq_planning_job j on j.id=p.job_id where p.outing_id=? order by"
                    + " p.version desc",
                out)));
    data.set(
        "events",
        JSON.valueToTree(
            db.rows("select * from jq_progress_event where outing_id=? order by seq", out)));
    data.set(
        "expenses",
        JSON.valueToTree(db.rows("select * from jq_expense where outing_id=? order by seq", out)));
    data.set(
        "feedback", JSON.valueToTree(db.rows("select * from jq_feedback where outing_id=?", out)));
    var jobs =
        db.rows(
            "select id,state,result from jq_planning_job where outing_id=? order by created_at desc"
                + " limit 1",
            out);
    if (!jobs.isEmpty()) data.set("job", jobs.getFirst());
    if (active != null) {
      var activeSnapshot =
          db.one(
              "select s.payload from jq_brief_snapshot s join jq_planning_job j on"
                  + " j.snapshot_id=s.id join jq_plan_version p on j.id=p.job_id where p.id=? and"
                  + " p.outing_id=?",
              active,
              out);
      data.set("proposedBrief", snap.get("brief"));
      data.set("brief", activeSnapshot.at("/payload/brief"));
    }
    var actions = data.putArray("actions");
    actions.add("DELETE");
    if (!ended(o)) {
      actions.add("PLAN");
      if ("PLANNED".equals(str(o, "state")) && active != null) actions.add("START");
      if (active != null && "IN_PROGRESS".equals(str(o, "state"))) {
        actions.add("PROGRESS");
        actions.add("PARTIAL");
        actions.add("COMPLETED");
      }
      actions.add("CANCELLED");
    } else actions.add("FEEDBACK");
    return data;
  }

  ObjectNode submit(ObjectNode owner, ObjectNode o, ObjectNode body, boolean fresh) {
    String out = oid(o), user = oid(owner);
    String type = body.path("type").asText("PLAN");
    check(
        Set.of("PLAN", "REPLAN", "REPLACE_STOP", "REVIEW").contains(type) && !ended(o),
        "请检查任务类型和行程状态");
    ObjectNode snap = fresh ? obj("schema", 2, "brief", obj(), "permissions", obj()) : snapshot(o);
    ObjectNode b = brief(snap);
    String active = str(o, "activePlanId");
    if (active != null) {
      check(active.equals(str(body, "basePlanId")), "请基于当前生效版本修改");
      var prior =
          db.one(
              "select s.payload from jq_brief_snapshot s join jq_planning_job j on"
                  + " j.snapshot_id=s.id join jq_plan_version p on j.id=p.job_id where p.id=? and"
                  + " p.outing_id=?",
              active,
              out);
      snap = (ObjectNode) prior.get("payload");
      b = brief(snap);
    }
    snap.remove(
        List.of(
            "target", "actual", "paid", "available", "currentPlace", "delayMinutes", "trigger"));
    snap.put("requestType", type);
    if (!o.path("needsAttention").asBoolean() || active != null) snap.remove("previous");
    if (body.get("brief") instanceof ObjectNode patch) {
      check(!patch.has("ownerId"), "不能指定身份");
      if (active != null || snap.has("previous")) {
        check(
            !patch.has("departAt")
                && !patch.has("partySize")
                && !patch.has("scope")
                && !patch.has("area"),
            "已有生效计划，请保持日期、范围和人数");
        if (patch.has("locks"))
          for (var l : b.path("locks"))
            check(
                lock(patch, ref(l)).equals(l) || body.path("confirmUnlock").asBoolean(), "请先确认解锁");
      }
      b.setAll(patch);
    }
    if (!b.hasNonNull("area"))
      for (var place : Catalog.ALL)
        if (b.path("note").asText().contains(place.area())) {
          b.put("area", place.area());
          break;
        }
    if (body.get("permissions") instanceof ObjectNode perms) {
      perms
          .fields()
          .forEachRemaining(
              e ->
                  check(
                      Set.of("model", "weather", "web", "map", "memory", "backgroundReview")
                              .contains(e.getKey())
                          && e.getValue().isBoolean(),
                      "授权格式有误"));
      snap.set("permissions", perms);
    }
    if (active != null) {
      var old = plan(out, active);
      snap.set("previous", old);
      if (body.path("confirmedClosed").asBoolean()) {
        String closed = required(body, "stopKey", 64);
        check(
            type.equals("REPLACE_STOP")
                && db.count(
                        "select count(*) from jq_progress_event where outing_id=? and stop_key=?",
                        out,
                        closed)
                    == 0,
            "请确认未出发的站点");
        db.update("update jq_plan_version set state='INVALID' where id=?", active);
        db.update("update jq_outing set active_plan_id=null,needs_attention=true where id=?", out);
        silence(active);
        active = null;
        db.update("insert into jq_outbox(id,outing_id,kind) values(?,?,'INVALID')", id(), out);
      }
      if (type.equals("REPLACE_STOP")) {
        String k = required(body, "stopKey", 64);
        check(
            db.count(
                    "select count(*) from jq_stop where plan_id=? and stop_key=?",
                    str(o, "activePlanId"),
                    k)
                == 1,
            "请选择原行程中的站点");
        snap.put("target", k);
        if (body.path("confirmedClosed").asBoolean()) snap.put("closed", k);
      }
    }
    boolean ongoing = "IN_PROGRESS".equals(str(o, "state"));
    var actual = snap.putObject("actual");
    var paid = snap.putObject("paid");
    for (var e : db.rows("select * from jq_progress_event where outing_id=? order by seq", out)) {
      String key = str(e, "stopKey");
      if (key != null) actual.withObject("/" + key).put(str(e, "action"), str(e, "actualAt"));
    }
    if (body.hasNonNull("currentPlace") && !body.path("currentPlace").asText().isBlank()) {
      check(ongoing && snap.at("/permissions/map").asBoolean(), "当前地点仅用于已授权地图的进行中行程");
      snap.put("currentPlace", required(body, "currentPlace", 80));
    }
    int delay = body.path("delayMinutes").asInt();
    check(delay >= 0 && delay <= 720, "延误应在 0 至 720 分钟内");
    snap.put("delayMinutes", delay);
    if (ongoing)
      snap.put(
          "available",
          now().toEpochSecond()
              + Math.max(0, Math.min(720, body.path("delayMinutes").asInt())) * 60L);
    if (snap.has("target")) check(!frozen(snap, str(snap, "target")), "已发生、预约或锁定的站点不可替换");
    for (var e : db.rows("select * from jq_expense where outing_id=? order by seq", out))
      paid.put(str(e, "itemId"), e.path("amountFen").asLong());
    if (snap.has("closed")) {
      var excluded = new LinkedHashSet<>(strings(b.path("exclude")));
      excluded.add(str(snap, "closed"));
      b.set("exclude", JSON.valueToTree(excluded));
    }
    for (var lock : b.path("locks"))
      if (ref(lock).startsWith("m")) {
        boolean bound = false;
        for (var previous : snap.at("/previous/stops"))
          if (ref(lock).equals(ref(previous))) bound = true;
        check(bound, "仅能锁定原行程中的分店");
      }
    validateBrief(b, ongoing);
    long rev = o.path("revision").asLong() + (fresh ? 0 : 1);
    String sid = id();
    db.stale(out);
    db.update(
        "insert into jq_brief_snapshot(id,outing_id,revision,source,payload) values(?,?,?,?,@json)",
        sid,
        out,
        rev,
        type,
        snap);
    db.update(
        "update jq_outing set revision=?,snapshot_id=?,updated_at=current_timestamp where id=?",
        rev,
        sid,
        out);
    var response = obj("outingId", out, "activePlanId", active, "revision", rev, "state", "DRAFT");
    if (!body.path("submit").asBoolean(true)) return response;
    check(
        db.count(
                "select count(*) from jq_planning_job j join jq_outing o on o.id=j.outing_id where"
                    + " o.owner_id=? and j.state in ('QUEUED','RUNNING')",
                user)
            < 5,
        "请先完成已有任务");
    String job = id();
    db.update(
        "insert into"
            + " jq_planning_job(id,outing_id,base_revision,execution_seq,consent_revision,snapshot_id,base_plan_id,deadline,policy_version)"
            + " values(?,?,?,?,?,?,?,?,4)",
        job,
        out,
        rev,
        o.path("executionSeq").asLong(),
        owner.path("consentRevision").asLong(),
        sid,
        active,
        now().plusSeconds(45));
    db.event(job, "QUEUED");
    return response.put("jobId", job).put("state", "QUEUED");
  }

  void savePlan(String out, String job, ObjectNode p) {
    String pid = str(p, "planId");
    int version = 1 + db.count("select count(*) from jq_plan_version where outing_id=?", out);
    db.update(
        "insert into"
            + " jq_plan_version(id,outing_id,job_id,parent_id,version,validation,valid_until,payload)"
            + " values(?,?,?,?,?,?,?,@json)",
        pid,
        out,
        job,
        str(p, "parentId"),
        version,
        str(p, "validation"),
        time(str(p, "validUntil")),
        p);
    int i = 0;
    for (var s : p.path("stops")) {
      if (s.hasNonNull("definition")) {
        if (db.pg)
          db.update(
              "insert into jq_place values(?,?,?,?) on conflict(id) do nothing",
              ref(s),
              "武汉",
              str(s, "name"),
              s.path("coordinateSystem").asText("GCJ-02"));
        else
          db.update(
              "merge into jq_place key(id) values(?,?,?,?)",
              ref(s),
              "武汉",
              str(s, "name"),
              s.path("coordinateSystem").asText("GCJ-02"));
      }
      for (var fact : s.path("evidence")) {
        String fid = str(fact, "id");
        if (db.count("select count(*) from jq_evidence where id=? and outing_id=?", fid, out) == 0)
          db.update(
              "insert into jq_evidence values(?,?,?,@json)",
              fid,
              out,
              time(str(fact, "expiresAt")),
              fact);
        db.update("insert into jq_plan_evidence values(?,?)", pid, fid);
      }
      db.update(
          "insert into jq_stop values(?,?,?,?,?,?,?)",
          pid,
          i++,
          str(s, "stopKey"),
          ref(s),
          time(str(s, "start")),
          time(str(s, "end")),
          str(s, "lock"));
      for (String field : List.of("name", "costFen", "start")) {
        if (!s.hasNonNull(field)) continue;
        String evidence = id();
        var ev =
            obj(
                "schema",
                2,
                "subjectId",
                str(s, "poiId"),
                "field",
                field,
                "value",
                s.get(field),
                "unit",
                field.equals("costFen") ? "fen" : "",
                "sourceType",
                p.has("verifiedByOwner")
                    ? "OWNER"
                    : field.equals("name") && !s.path("estimated").asBoolean()
                        ? OpenMap.osm(str(s, "poiId")) ? "OSM" : "AMAP"
                        : field.equals("start") ? "SOLVER" : "CALCULATED",
                "sourceRef",
                ref(s),
                "observedAt",
                p.get("observedAt"),
                "expiresAt",
                p.get("validUntil"),
                "appliesFrom",
                s.get("start"),
                "appliesTo",
                s.get("end"),
                "confidence",
                str(p, "validation"),
                "conflict",
                false);
        db.update(
            "insert into jq_evidence values(?,?,?,@json)",
            evidence,
            out,
            time(str(p, "validUntil")),
            ev);
        db.update("insert into jq_plan_evidence values(?,?)", pid, evidence);
      }
    }
    i = 0;
    for (var l : p.path("legs"))
      db.update(
          "insert into jq_leg values(?,?,?,?,?)",
          pid,
          i++,
          str(l, "mode"),
          l.hasNonNull("seconds") ? l.path("seconds").asInt() : null,
          l.path("fareFen").isNull() ? null : l.path("fareFen").asLong());
  }

  ObjectNode eligible(ObjectNode owner, ObjectNode o, String pid) {
    var j =
        db.one(
            "select j.*,p.valid_until,p.validation from jq_planning_job j join jq_plan_version p on"
                + " p.job_id=j.id where p.id=? and p.outing_id=? and p.state='PROPOSED'",
            pid,
            oid(o));
    check(
        j.path("policyVersion").asInt() >= 4
            && !ended(o)
            && current(j, o, owner)
            && time(str(j, "validUntil")).isAfter(now()),
        "方案已过期或条件已变化，请重新规划");
    return j;
  }

  static boolean current(JsonNode j, JsonNode o, JsonNode owner) {
    return j.path("baseRevision").asLong() == o.path("revision").asLong()
        && j.path("executionSeq").asLong() == o.path("executionSeq").asLong()
        && j.path("consentRevision").asLong() == owner.path("consentRevision").asLong()
        && Objects.equals(str(j, "basePlanId"), str(o, "activePlanId"))
        && Objects.equals(str(j, "snapshotId"), str(o, "snapshotId"));
  }

  ObjectNode verify(ObjectNode owner, ObjectNode o, ObjectNode body) {
    String pid = required(body, "planId", 36);
    var j = eligible(owner, o, pid);
    check(
        body.path("confirmed").asBoolean() && "UNKNOWN".equals(str(j, "validation")),
        "请逐项核实实际地点、营业、入场、费用和转场");
    var x = (ObjectNode) j.get("checkpoint");
    var p = plan(oid(o), pid);
    var keys = new ArrayList<String>();
    for (var s : p.path("stops")) keys.add(str(s, "stopKey"));
    var in = Routing.choose(x, input(x, keys));
    var vs = new ArrayList<Visit>();
    var ls = new ArrayList<Leg>();
    for (var v : in.visits()) {
      if (v.skipped() || v.left() > 0) {
        vs.add(v);
        continue;
      }
      long cost = amount(body.path("costs").path(v.key()));
      vs.add(
          new Visit(
              v.key(),
              v.open(),
              v.close(),
              v.lastEntry(),
              v.fixed(),
              v.queue(),
              v.preferred(),
              v.min(),
              new Charge(cost, cost, false),
              true,
              v.arrived(),
              v.left(),
              v.skipped()));
    }
    int i = 0;
    for (var l : in.legs()) {
      if (l.mode().equals("NONE") || x.path("actual").has(l.to())) {
        ls.add(l);
        continue;
      }
      var item = body.path("legs").path(i++);
      String mode = required(item, "mode", 12);
      var modes = strings(brief(x).path("modes"));
      check(
          Set.of("TRANSIT", "WALK").contains(mode)
              && (modes.isEmpty() ? mode.equals("WALK") : modes.contains(mode)),
          "交通方式不符合要求");
      int minutes = item.path("minutes").asInt(-1);
      int walk = mode.equals("WALK") ? minutes : item.path("walk").asInt(-1);
      check(minutes > 0 && minutes <= 720 && walk >= 0 && walk <= minutes, "请核对转场和步行分钟");
      long fare = mode.equals("WALK") ? 0 : amount(item.path("fareFen"));
      ls.add(
          new Leg(
              l.from(),
              l.to(),
              mode,
              minutes * 60,
              walk * 60,
              0,
              mode.equals(l.mode()) ? l.lastDeparture() : Long.MAX_VALUE,
              new Charge(fare, fare, false),
              true));
    }
    var verified =
        new Input(
            in.depart(),
            in.meet(),
            in.buffer(),
            in.deadline(),
            in.party(),
            in.budget(),
            in.transport(),
            in.walkLimit(),
            vs,
            ls,
            in.round(),
            in.paid(),
            in.available());
    var r = Solver.solve(verified);
    check(r.validation().equals("PASS"), String.join("，", r.problems()));
    var next = render(x, verified, r);
    check(next != null, "站点已变化，请重查");
    next.put("verifiedByOwner", true).put("verifiedFrom", pid);
    for (var node : next.path("stops")) {
      var stop = (ObjectNode) node;
      String k = str(stop, "stopKey");
      var location = body.path("locations").path(k);
      if (!location.isMissingNode()) {
        check(
            stop.path("estimated").asBoolean()
                && !stop.path("ownerLocation").asBoolean()
                && !frozen(x, k),
            "不可改动已绑定的地点");
        stop.remove(List.of("lat", "lng", "definition", "evidence", "facts"));
        stop.put(
            "poiId",
            "owner:"
                + hash(oid(o)
                        + ":"
                        + required(location, "name", 80)
                        + ":"
                        + required(location, "address", 120))
                    .substring(0, 20));
        stop.put("name", required(location, "name", 80))
            .put("address", required(location, "address", 120))
            .put("ownerLocation", true);
      }
    }
    var identities = new HashSet<String>();
    for (var s : next.path("stops")) {
      check(identities.add(str(s, "poiId")), "不能重复同一地点");
      ((ObjectNode) s).put("source", "本人核实 · 非商家订单");
    }
    for (var l : next.path("legs")) ((ObjectNode) l).put("source", "本人核实");
    savePlan(oid(o), oid(j), next);
    return next;
  }

  void remind(String p, String kind, String k, OffsetDateTime when) {
    if (when.isAfter(now()))
      db.update(
          "insert into jq_reminder(id,plan_id,kind,stop_key,due_at) values(?,?,?,?,?)",
          id(),
          p,
          kind,
          k,
          when);
  }

  void silence(String pid) {
    db.update("update jq_reminder set state='CANCELLED' where plan_id=? and state='PENDING'", pid);
  }

  void adopt(ObjectNode owner, ObjectNode o, ObjectNode body) {
    String out = oid(o), pid = required(body, "planId", 36), old = str(o, "activePlanId");
    var job = eligible(owner, o, pid);
    check(str(job, "validation").equals("PASS"), "仍有待核实项");
    var p = plan(out, pid);
    boolean ongoing = "IN_PROGRESS".equals(str(o, "state"));
    check(
        ongoing ? time(str(p, "finishAt")).isAfter(now()) : time(str(p, "departAt")).isAfter(now()),
        "计划已过时，请重排");
    silence(old);
    db.update("update jq_plan_version set state='SUPERSEDED' where id=?", old);
    db.update(
        "update jq_plan_version set state='SUPERSEDED' where outing_id=? and state='PROPOSED' and"
            + " id<>?",
        out,
        pid);
    db.update("update jq_plan_version set state='ACTIVE' where id=?", pid);
    db.update(
        "update jq_outing set"
            + " revision=revision+1,active_plan_id=?,state=?,needs_attention=false,updated_at=current_timestamp"
            + " where id=?",
        pid,
        ongoing ? "IN_PROGRESS" : "PLANNED",
        out);
    var start = time(str(p, "departAt"));
    if (!ongoing) {
      remind(pid, "DEPART", "", start.minusMinutes(10));
      if (snapshot(o).at("/permissions/backgroundReview").asBoolean()
          && db.count(
                  "select count(*) from jq_consent where owner_id=? and scope='backgroundReview'"
                      + " and allowed=true",
                  oid(owner))
              == 1) remind(pid, "REVIEW", "", start.minusHours(2));
    }
    for (var s : p.path("stops")) {
      String k = str(s, "stopKey");
      if (db.count(
              "select count(*) from jq_progress_event where outing_id=? and stop_key=? and action"
                  + " in ('LEFT','SKIPPED')",
              out,
              k)
          > 0) continue;
      remind(pid, "LEAVE", k, time(str(s, "latestLeave")).minusMinutes(5));
      if ("USER_RESERVED".equals(str(s, "lock")))
        remind(pid, "RESERVED", k, time(str(s, "start")).minusMinutes(15));
    }
    db.update("insert into jq_outbox(id,outing_id,kind) values(?,?,'ADOPTED')", id(), out);
  }

  void progress(ObjectNode o, ObjectNode body, boolean expense) {
    String out = oid(o), pid = str(o, "activePlanId"), event = required(body, "eventId", 64);
    String action = expense ? "EXPENSE" : required(body, "action", 24);
    check(
        !ended(o)
            && Objects.equals(pid, str(body, "planId"))
            && (pid != null || action.equals("CANCELLED")),
        "请核对行程版本和状态");
    var at = time(required(body, "actualAt", 50));
    check(!at.isAfter(now().plusMinutes(1)), "不能记录未来进度");
    long seq = o.path("executionSeq").asLong() + 1;
    String state = str(o, "state"), key = str(body, "stopKey");
    boolean running = state.equals("IN_PROGRESS");
    if (expense) {
      check(
          running
              || "PLANNED".equals(state)
                  && body.path("kind").asText().matches("PREPAID|REFUND|CORRECTION"),
          "请先开始");
      String item = required(body, "itemId", 64);
      check(
          item.startsWith("extra:")
              || item.startsWith("leg:")
              || db.count("select count(*) from jq_stop where plan_id=? and stop_key=?", pid, item)
                  == 1,
          "费用项目无效");
      String kind = body.path("kind").asText("SET");
      check(Set.of("SET", "PREPAID", "REFUND", "CORRECTION").contains(kind), "费用类型无效");
      long net = amount(body.path("amountFen"));
      if (kind.equals("REFUND")) {
        var paid =
            db.rows(
                "select amount_fen from jq_expense where outing_id=? and item_id=? order by seq"
                    + " desc limit 1",
                out,
                item);
        check(!paid.isEmpty() && paid.getFirst().path("amountFen").asLong() >= net, "退款超出已付");
        net = paid.getFirst().path("amountFen").asLong() - net;
      }
      db.update(
          "insert into jq_expense(outing_id,event_id,seq,item_id,amount_fen,actual_at,kind)"
              + " values(?,?,?,?,?,?,?)",
          out,
          event,
          seq,
          item,
          net,
          at,
          kind);
    } else {
      if (pid != null && !action.equals("CANCELLED"))
        check(
            at.toLocalDate().equals(time(str(plan(out, pid), "departAt")).toLocalDate()),
            "请在出行当天记录");
      var prior = db.rows("select * from jq_progress_event where outing_id=? order by seq", out);
      if (!prior.isEmpty())
        check(!at.isBefore(time(str(prior.getLast(), "actualAt"))), "实际时刻早于上一条记录");
      var pending =
          db.rows(
              "select stop_key from jq_stop s where plan_id=? and not exists(select 1 from"
                  + " jq_progress_event e where e.outing_id=? and e.stop_key=s.stop_key and"
                  + " e.action in ('LEFT','SKIPPED')) order by ordinal",
              pid,
              out);
      switch (action) {
        case "START" -> {
          check(state.equals("PLANNED"), "仅已采纳行程可以开始");
          state = "IN_PROGRESS";
        }
        case "ARRIVED", "LEFT", "SKIPPED" -> {
          check(
              running
                  && !pending.isEmpty()
                  && Objects.equals(key, str(pending.getFirst(), "stopKey")),
              "请按顺序记录当前站");
          boolean arrived =
              db.count(
                      "select count(*) from jq_progress_event where outing_id=? and stop_key=? and"
                          + " action='ARRIVED'",
                      out,
                      key)
                  > 0;
          check(arrived == action.equals("LEFT"), "请核对到达或离开状态");
          if (!action.equals("ARRIVED"))
            db.update(
                "update jq_reminder set state='CANCELLED' where plan_id=? and stop_key=?",
                pid,
                key);
        }
        case "COMPLETED", "PARTIAL", "CANCELLED" -> {
          check(action.equals("CANCELLED") || running, "请先开始行程");
          if (action.equals("COMPLETED"))
            check(
                pending.isEmpty()
                    && prior.stream().noneMatch(e -> str(e, "action").equals("SKIPPED")),
                "还有未完成站点，可选择部分完成");
          state = action;
          silence(pid);
        }
        default -> throw new Problem(422, "ACTION", "操作无效");
      }
      if (!Set.of("ARRIVED", "LEFT", "SKIPPED").contains(action)) key = null;
      if (pid != null)
        db.update(
            "insert into jq_progress_event values(?,?,?,?,?,?,?)",
            out,
            event,
            seq,
            pid,
            key,
            action,
            at);
    }
    db.stale(out);
    db.update(
        "update jq_outing set"
            + " execution_seq=?,revision=revision+1,state=?,updated_at=current_timestamp where"
            + " id=?",
        seq,
        state,
        out);
    db.update("insert into jq_outbox(id,outing_id,kind) values(?,?,?)", id(), out, action);
    if (pid != null && (expense || Set.of("LEFT", "SKIPPED", "ARRIVED").contains(action))) {
      var plan = plan(out, pid);
      boolean disruption = action.equals("SKIPPED");
      if (expense) {
        long delta = 0;
        var ledger = new HashMap<String, Long>();
        for (var row :
            db.rows(
                "select item_id,amount_fen from jq_expense where outing_id=? order by seq", out))
          ledger.put(str(row, "itemId"), row.path("amountFen").asLong());
        for (var stop : plan.path("stops"))
          if (ledger.containsKey(ref(stop)))
            delta += ledger.remove(ref(stop)) - stop.path("costFen").asLong();
        for (var leg : plan.path("legs")) {
          var amount = ledger.remove("leg:" + str(leg, "from") + ":" + str(leg, "to"));
          if (amount != null && plan.path("includeTransport").asBoolean())
            delta += amount - leg.path("fareFen").asLong();
        }
        for (long amount : ledger.values()) delta += amount;
        disruption = delta > 0;
      } else
        for (var stop : plan.path("stops"))
          if (ref(stop).equals(key)
              && at.isAfter(
                  time(str(stop, action.equals("ARRIVED") ? "start" : "end")).plusMinutes(5)))
            disruption = true;
      if (disruption) {
        db.update("update jq_outing set needs_attention=true where id=?", out);
        if (db.count(
                    "select count(*) from jq_consent where owner_id=? and scope='backgroundReview'"
                        + " and allowed=true",
                    str(o, "ownerId"))
                == 1
            && db.one(
                    "select s.payload from jq_brief_snapshot s join jq_planning_job j on"
                        + " s.id=j.snapshot_id join jq_plan_version p on j.id=p.job_id where"
                        + " p.id=?",
                    pid)
                .at("/payload/permissions/backgroundReview")
                .asBoolean()) {
          db.update(
              "update jq_reminder set state='CANCELLED' where plan_id=? and kind='REVIEW' and"
                  + " state='PENDING'",
              pid);
          remind(pid, "REVIEW", "", now().plusSeconds(3));
        }
      }
    }
  }
}
