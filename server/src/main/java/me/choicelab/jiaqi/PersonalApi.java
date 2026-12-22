package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.Trips.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v2")
class PersonalApi {
  final Store db;
  final Identity auth;
  final Trips trips;

  final LocalEmbeddings embeddings;

  PersonalApi(Store db, Identity auth, Trips trips, LocalEmbeddings embeddings) {
    this.embeddings = embeddings;
    this.db = db;
    this.auth = auth;
    this.trips = trips;
  }

  @ExceptionHandler(Problem.class)
  ResponseEntity<?> problem(Problem e) {
    var r = ResponseEntity.status(e.status);
    if (e.status == 429) r.header("Retry-After", "60");
    return r.body(
        obj(
            "code",
            e.code,
            "message",
            e.getMessage(),
            "retryable",
            e.status == 429 || e.status >= 500,
            "requestId",
            id(),
            "currentRevision",
            e.revision,
            "fields",
            List.of()));
  }

  @ExceptionHandler({org.springframework.dao.DuplicateKeyException.class})
  ResponseEntity<?> conflict() {
    return problem(new Problem(409, "DUPLICATE", "事件或记录已存在"));
  }

  @ExceptionHandler({
    org.springframework.http.converter.HttpMessageNotReadableException.class,
    IllegalArgumentException.class
  })
  ResponseEntity<?> malformed() {
    return problem(new Problem(400, "INVALID", "请检查请求格式"));
  }

  String digest(HttpServletRequest req) {
    return (String) req.getAttribute("owner");
  }

  @GetMapping("/config")
  @Transactional
  ObjectNode config(HttpServletRequest req, HttpServletResponse res) {
    return auth.config(digest(req), res);
  }

  @GetMapping("/me")
  ObjectNode me(HttpServletRequest req) {
    var u = auth.user(digest(req), false);
    return obj("ownerId", oid(u), "email", u.get("email"), "consents", auth.consents(oid(u)));
  }

  @GetMapping("/me/export")
  @Transactional(readOnly = true)
  ObjectNode export(HttpServletRequest req) {
    var user = oid(auth.user(digest(req), false));
    var bundle =
        obj(
            "schema",
            2,
            "exportedAt",
            now(),
            "preferences",
            preferences(req),
            "consents",
            auth.consents(user),
            "wishes",
            wishes(req));
    var records = bundle.putArray("outings");
    for (var o : db.rows("select * from jq_outing where owner_id=? order by updated_at", user)) {
      var data = trips.detail(o);
      data.set(
          "plans",
          JSON.valueToTree(
              db.rows(
                  "select version,state,payload from jq_plan_version where outing_id=? order by"
                      + " version",
                  oid(o))));
      records.add(data);
    }
    return bundle;
  }

  @GetMapping("/me/consents")
  ObjectNode consents(HttpServletRequest req) {
    return auth.consents(oid(auth.user(digest(req), false)));
  }

  @PostMapping("/me/memory-preview")
  ObjectNode preview(HttpServletRequest req, @RequestBody ObjectNode input) {
    String user = oid(auth.user(digest(req), false));
    check(auth.consents(user).path("memory").asBoolean(), "请先开启个人记忆");
    check(
        input.get("brief") instanceof ObjectNode && input.path("allowMemory").asBoolean(),
        "本次未授权记忆");
    var x = obj("brief", input.get("brief"));
    TripAgent.validateBrief(TripAgent.brief(x), false);
    try {
      PreferenceRecall.load(db, user, x, embeddings);
    } catch (IllegalStateException e) {
      throw new Problem(503, "MEMORY_UNAVAILABLE", "语义记忆暂时不可用");
    }
    check(auth.consents(user).path("memory").asBoolean(), "记忆授权已撤销");
    return x;
  }

  @GetMapping("/me/preferences")
  List<ObjectNode> preferences(HttpServletRequest req) {
    return db.rows(
        "select tag,content,source_id,agreed_at from jq_preference where owner_id=?",
        oid(auth.user(digest(req), false)));
  }

  @GetMapping("/wishes")
  List<ObjectNode> wishes(HttpServletRequest req) {
    return db.rows(
        "select id,title from jq_wish where owner_id=?", oid(auth.user(digest(req), false)));
  }

  @GetMapping("/discovery")
  ObjectNode discovery(HttpServletRequest req) {
    auth.user(digest(req), false);
    var items = JSON.createArrayNode();
    for (var p : Catalog.ALL) {
      var item = (ObjectNode) JSON.valueToTree(p);
      item.remove(List.of("lng", "lat", "cost", "open", "close"));
      items.add(item);
    }
    return obj("source", "武汉地点检索词，须经高德查验", "version", "4", "items", items);
  }

  @GetMapping("/inbox")
  List<ObjectNode> inbox(HttpServletRequest req) {
    return db.rows(
        "select m.id,m.outing_id,m.kind,m.next_at from jq_outbox m join jq_outing o on"
            + " m.outing_id=o.id where o.owner_id=? and m.state='PENDING' order by m.next_at limit"
            + " 100",
        oid(auth.user(digest(req), false)));
  }

  @GetMapping("/outings")
  ObjectNode history(HttpServletRequest req, @RequestParam(required = false) String cursor) {
    String user = oid(auth.user(digest(req), false));
    String sql =
        "select id,revision,state,active_plan_id,updated_at,needs_attention from jq_outing where"
            + " owner_id=?";
    String suffix = " order by updated_at desc,id desc limit 21";
    List<ObjectNode> rows;
    if (cursor == null) rows = db.rows(sql + suffix, user);
    else {
      var anchor = db.outing(user, cursor, false);
      var at = time(str(anchor, "updatedAt"));
      rows =
          db.rows(
              sql + " and (updated_at<? or (updated_at=? and id<?))" + suffix,
              user,
              at,
              at,
              cursor);
    }
    String next = null;
    if (rows.size() > 20) {
      rows.removeLast();
      next = oid(rows.getLast());
    }
    for (var row : rows) {
      var s =
          db.one(
              "select s.payload from jq_brief_snapshot s join jq_outing o on s.id=o.snapshot_id"
                  + " where o.id=? and o.owner_id=?",
              oid(row),
              user);
      row.set("area", s.at("/payload/brief/area"));
      row.set("departAt", s.at("/payload/brief/departAt"));
    }
    return obj("items", rows, "nextCursor", next);
  }

  @GetMapping("/outings/{out}")
  @Transactional
  ResponseEntity<?> detail(HttpServletRequest req, @PathVariable String out) {
    var o = db.outing(oid(auth.user(digest(req), false)), out, true);
    return reply(200, trips.detail(o));
  }

  @GetMapping("/outings/{out}/plans/{pid}")
  ResponseEntity<?> plan(
      HttpServletRequest req, @PathVariable String out, @PathVariable String pid) {
    var o = db.outing(oid(auth.user(digest(req), false)), out, false);
    var p = trips.plan(out, pid);
    p.set(
        "evidence",
        JSON.valueToTree(
            db.rows(
                "select e.id,e.payload from jq_evidence e join jq_plan_evidence pe on"
                    + " e.id=pe.evidence_id where e.outing_id=? and pe.plan_id=?",
                out,
                pid)));
    return reply(200, p.put("revision", o.path("revision").asLong()));
  }

  ObjectNode job(String user, String jid) {
    var j =
        db.one(
            "select j.id,j.outing_id,j.state,j.base_revision,j.result,j.deadline from"
                + " jq_planning_job j join jq_outing o on o.id=j.outing_id where j.id=? and"
                + " o.owner_id=?",
            jid,
            user);
    if (j.get("result") instanceof ObjectNode r) j.setAll(r);
    j.remove("result");
    return j.put("jobId", jid);
  }

  @GetMapping("/jobs/{jid}")
  ObjectNode status(HttpServletRequest req, @PathVariable String jid) {
    return job(oid(auth.user(digest(req), false)), jid);
  }

  @GetMapping(value = "/jobs/{jid}/events", produces = "text/event-stream;charset=UTF-8")
  String events(
      HttpServletRequest req,
      @PathVariable String jid,
      @RequestHeader(value = "Last-Event-ID", defaultValue = "0") long last) {
    var u = oid(auth.user(digest(req), false));
    job(u, jid);
    var stream = new StringBuilder(": replay\n\n");
    for (var r :
        db.rows(
            "select job_id,seq,stage,state from jq_job_event where job_id=? and seq>? order by seq"
                + " limit 128",
            jid,
            last))
      stream.append("id: ").append(r.get("seq")).append("\ndata: ").append(r).append("\n\n");
    return stream.toString();
  }

  static ResponseEntity<?> reply(int status, ObjectNode data) {
    var resp = ResponseEntity.status(status);
    if (data.has("revision")) resp.eTag("\"" + data.get("revision") + "\"");
    return resp.body(data);
  }

  @RequestMapping(
      value = {
        "/outings",
        "/outings/{out}",
        "/outings/{out}/{action}",
        "/jobs/{jid}/{action}",
        "/auth/{action}",
        "/session",
        "/me",
        "/me/consents",
        "/me/preferences/{tag}",
        "/wishes",
        "/wishes/{wid}",
        "/legacy/import",
        "/inbox/{mid}"
      },
      method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE})
  @Transactional
  ResponseEntity<?> write(
      HttpServletRequest req,
      HttpServletResponse res,
      @PathVariable Map<String, String> path,
      @RequestBody(required = false) ObjectNode input) {
    String digest = digest(req);
    var u = auth.user(digest, true);
    String user = oid(u);
    String method = req.getMethod(),
        route = req.getRequestURI().substring("/api/v2".length()),
        action = path.get("action");
    var b = input == null ? obj() : input;
    check(!b.has("ownerId"), "不能指定身份");
    String key = req.getHeader("Idempotency-Key");
    if (key == null || !key.matches("[A-Za-z0-9._:-]{1,120}"))
      throw new Problem(400, "KEY", "缺少有效请求键");
    String rid = hash(method + " " + route + " " + key), payload = hash(canonical(b));
    var prior =
        db.rows(
            "select digest,status,result from jq_idempotency where owner_id=? and request_key=?",
            user,
            rid);
    if (!prior.isEmpty()) {
      var p = prior.getFirst();
      if (!payload.equals(str(p, "digest"))) throw new Problem(409, "KEY_REUSED", "同一请求键不能用于不同内容");
      return reply(p.get("status").asInt(), (ObjectNode) p.get("result"));
    }
    boolean post = method.equals("POST"),
        delete = method.equals("DELETE"),
        put = method.equals("PUT");
    String out = path.get("out"), etag = req.getHeader("If-Match");
    int status = 200;
    var result = obj("ok", true);
    if (post && route.equals("/auth/challenges")) result = auth.challenge(digest, b);
    else if (post && route.equals("/auth/verify")) {
      result = auth.verify(digest, u, b, res);
      if (result.has("invalidCode")) return problem(new Problem(422, "INVALID_CODE", "验证码错误"));
      return reply(200, result);
    } else if (delete && (route.equals("/me") || route.equals("/session"))) {
      if (route.equals("/me")) {
        check(
            b.path("confirm").asBoolean()
                && (!u.hasNonNull("email")
                    || u.hasNonNull("verifiedAt")
                        && time(str(u, "verifiedAt")).isAfter(now().minusMinutes(5))),
            "请先重新验证或确认删除");
        db.update("delete from outings where owner_id=?", digest);
        db.closeOwner(user);
      } else db.update("delete from jq_session where digest=?", digest);
      auth.issue(res, null, false);
      return reply(200, result);
    } else if (put && route.equals("/me/consents")) {
      auth.change(user, b);
      result = auth.consents(user);
    } else if (path.containsKey("tag") && (delete || put)) {
      String tag = path.get("tag");
      check(tag.length() <= 40, "标签过长");
      db.update("delete from jq_preference where owner_id=? and tag=?", user, tag);
      if (put) {
        check(auth.consents(user).path("memory").asBoolean(), "请先开启个人记忆");
        check(PersonalDefaults.valid(tag, required(b, "content", 120)), "常用规划条件格式或范围有误");
        db.update(
            "insert into jq_preference(owner_id,tag,content) values(?,?,?)",
            user,
            tag,
            required(b, "content", 120));
      }
      auth.invalidate(user);
    } else if (post && route.equals("/wishes")) {
      String wid = id();
      db.update("insert into jq_wish values(?,?,?)", wid, user, required(b, "title", 120));
      result.put("id", wid);
    } else if (delete && path.containsKey("wid"))
      db.update("delete from jq_wish where owner_id=? and id=?", user, path.get("wid"));
    else if (post && path.containsKey("mid")) {
      if (db.update(
              "update jq_outbox set state='ACKNOWLEDGED' where id=? and outing_id in (select id"
                  + " from jq_outing where owner_id=?)",
              path.get("mid"),
              user)
          != 1) throw missing();
    } else if (post && route.equals("/legacy/import")) result = legacy(user, digest, b);
    else if (post && route.equals("/outings")) {
      out = id();
      db.update("insert into jq_outing(id,owner_id) values(?,?)", out, user);
      result = trips.submit(u, db.outing(user, out, true), b, true);
      status = result.has("jobId") ? 202 : 201;
    } else if (post && path.containsKey("jid")) {
      var j = job(user, path.get("jid"));
      out = str(j, "outingId");
      var o = db.outing(user, out, true);
      match(o, etag);
      if (action.equals("cancel")) {
        check(
            db.update(
                    "update jq_planning_job set state='CANCELLED' where id=? and state in"
                        + " ('QUEUED','RUNNING','WAITING_INPUT')",
                    oid(j))
                == 1,
            "任务已结束");
        db.event(oid(j), "CANCELLED");
        result = job(user, oid(j)).put("revision", o.path("revision").asLong());
      } else {
        check(
            action.equals("answers")
                && "WAITING_INPUT".equals(str(j, "state"))
                && j.at("/question/id").asText().equals(required(b, "questionId", 36))
                && b.has("answer"),
            "问题无效");
        String field = j.at("/question/field").asText();
        db.update("update jq_planning_job set state='RESUMED' where id=?", oid(j));
        db.event(oid(j), "RESUMED");
        result =
            trips.submit(
                u,
                o,
                obj("brief", obj(field, b.get("answer")), "basePlanId", o.get("activePlanId")),
                false);
        status = 202;
      }
    } else if (out != null) {
      var o = db.outing(user, out, true);
      match(o, etag);
      if (delete && action == null) {
        if (db.count(
                "select count(*) from jq_preference p join jq_feedback f on p.source_id=f.id where"
                    + " f.outing_id=?",
                out)
            > 0) auth.invalidate(user);
        db.erase(user, out);
        out = null;
      } else if (post && action != null) {
        switch (action) {
          case "jobs" -> {
            result = trips.submit(u, o, b, false);
            status = result.has("jobId") ? 202 : 201;
          }
          case "verify" ->
              result = trips.verify(u, o, b).put("revision", o.path("revision").asLong());
          case "adopt" -> trips.adopt(u, o, b);
          case "events", "expenses" -> trips.progress(o, b, action.equals("expenses"));
          case "feedback" -> {
            check(ended(o) && o.hasNonNull("activePlanId"), "请先结束行程");
            String k = str(b, "stopKey");
            int rating = b.path("rating").asInt();
            check(
                rating >= 1
                    && rating <= 5
                    && b.path("note").asText().length() <= 500
                    && (k == null
                        || db.count(
                                "select count(*) from jq_stop where plan_id=? and stop_key=?",
                                str(o, "activePlanId"),
                                k)
                            == 1),
                "请检查评分及站点");
            String feedback = id();
            db.update(
                "insert into jq_feedback values(?,?,?,?,?)",
                feedback,
                out,
                k,
                rating,
                str(b, "note"));
            if (b.path("remember").asBoolean()) {
              check(
                  auth.consents(user).path("memory").asBoolean() && k != null && rating >= 4,
                  "请先授权记忆并选择喜欢的具体站点");
              String tag = null;
              for (var stop : trips.plan(out, str(o, "activePlanId")).path("stops"))
                if (k.equals(str(stop, "stopKey"))) tag = str(stop, "type");
              check(tag != null && Catalog.TYPES.contains(tag), "站点类型无效");
              db.update(
                  "insert into jq_preference(owner_id,tag,content,source_id) values(?,?,?,?)",
                  user,
                  "feedback-" + feedback.substring(0, 12),
                  tag,
                  feedback);
              auth.invalidate(user);
            }
          }
          default -> throw missing();
        }
        if (!action.equals("jobs") && !action.equals("verify"))
          result = trips.detail(db.outing(user, out, false));
      } else throw missing();
    } else throw missing();
    db.update(
        "insert into jq_idempotency(owner_id,request_key,digest,outing_id,status,result)"
            + " values(?,?,?,?,?,@json)",
        user,
        rid,
        payload,
        out,
        status,
        result);
    return reply(status, result);
  }

  static Problem missing() {
    return new Problem(404, "NOT_FOUND", "未找到操作");
  }

  ObjectNode legacy(String user, String digest, ObjectNode b) {
    check(b.path("confirm").asBoolean(), "请确认导入旧记录");
    int imported = 0;
    for (var row :
        db.rows(
            "select id,request as old_request,result as old_result from outings where owner_id=?"
                + " and created>? order by created desc limit 40",
            digest,
            System.currentTimeMillis() - 30 * Jobs.DAY)) {
      if (db.count("select count(*) from jq_outing where legacy_id=?", oid(row)) > 0) continue;
      var old = parse(str(row, "oldRequest")).path("brief");
      String out = id(), snap = id();
      var day = LocalDate.parse(str(old, "date")).atStartOfDay(WH);
      var brief =
          obj(
              "area",
              old.get("area"),
              "scope",
              "ACTIVITY_ONLY",
              "departAt",
              day.plusMinutes(old.path("start").asInt()).toOffsetDateTime(),
              "latestArrival",
              day.plusMinutes(old.path("end").asInt()).toOffsetDateTime(),
              "preferences",
              List.of(old.path("me"), old.path("partner")),
              "budget",
              obj("amountFen", old.path("budget").asLong() * 100, "includeTransport", false),
              "note",
              "旧版参考 · 未计往返，未经重查");
      if (row.hasNonNull("oldResult")) {
        var plan = parse(str(row, "oldResult"));
        var stops = brief.putArray("legacyStops");
        for (var s : plan.path("stops"))
          stops.add(
              obj(
                  "name",
                  s.get("name"),
                  "costFen",
                  s.path("cost").asLong() * 100,
                  "start",
                  day.plusMinutes(s.path("start").asInt()).toOffsetDateTime(),
                  "end",
                  day.plusMinutes(s.path("end").asInt()).toOffsetDateTime()));
      }
      db.update(
          "insert into jq_outing(id,owner_id,state,legacy_id,snapshot_id)"
              + " values(?,?,'ARCHIVED',?,?)",
          out,
          user,
          oid(row),
          snap);
      db.update(
          "insert into jq_brief_snapshot values(?,?,1,'IMPORT',@json)",
          snap,
          out,
          obj("schema", 2, "brief", brief, "permissions", obj()));
      imported++;
    }
    return obj("imported", imported);
  }
}
