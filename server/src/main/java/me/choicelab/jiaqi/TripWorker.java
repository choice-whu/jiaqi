package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.Trips.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression(
    "'${JIAQI_ROLE:all}' != 'api'")
class TripWorker {
  final Store db;
  final TripAgent agent;
  final Trips trips;
  final Semaphore slots = new Semaphore(5);
  final ScheduledExecutorService pulse =
      Executors.newScheduledThreadPool(1, Thread.ofVirtual().factory());
  static final Logger log = LoggerFactory.getLogger(TripWorker.class);

  final LocalEmbeddings embeddings;

  TripWorker(Store db, TripAgent agent, Trips trips, LocalEmbeddings embeddings) {
    this.embeddings = embeddings;
    this.db = db;
    this.agent = agent;
    this.trips = trips;
  }

  @jakarta.annotation.PreDestroy
  void close() {
    pulse.shutdownNow();
  }

  @Scheduled(fixedDelay = 400)
  void poll() {
    for (var row :
        db.rows(
            "select id from jq_planning_job where state in ('QUEUED','RUNNING') and (state='QUEUED'"
                + " or lease_until<current_timestamp or deadline<=current_timestamp) order by"
                + " created_at limit 6")) {
      if (!slots.tryAcquire()) return;
      String job = oid(row);
      Thread.startVirtualThread(
          () -> {
            try {
              execute(job);
            } finally {
              slots.release();
            }
          });
    }
  }

  void execute(String job) {
    ObjectNode j =
        db.tx.execute(
            t -> {
              if (db.update(
                      "update jq_planning_job set attempts=attempts+1,state='RUNNING',lease_until=?"
                          + " where id=? and (state='QUEUED' or state='RUNNING' and"
                          + " (lease_until<current_timestamp or deadline<=current_timestamp))",
                      now().plusSeconds(10),
                      job)
                  == 0) return null;
              var row = db.one("select * from jq_planning_job where id=?", job);
              if (row.path("attempts").asInt() > 3 || !time(str(row, "deadline")).isAfter(now())) {
                db.update(
                    "update jq_planning_job set state='FAILED',result=@json where id=?",
                    obj("outcome", "LIMIT_REACHED", "message", "任务超时或重试耗尽"),
                    job);
                db.event(job, "TIMEOUT");
                return null;
              }
              db.event(job, "START");
              return row;
            });
    if (j == null) return;
    int attempt = j.path("attempts").asInt();
    Thread thread = Thread.currentThread();
    var heartbeat =
        pulse.scheduleAtFixedRate(
            () -> {
              if (db.update(
                      "update jq_planning_job set lease_until=? where id=? and attempts=? and"
                          + " state='RUNNING' and deadline>current_timestamp and"
                          + " lease_until>current_timestamp",
                      now().plusSeconds(10),
                      job,
                      attempt)
                  == 0) thread.interrupt();
            },
            3,
            3,
            TimeUnit.SECONDS);
    try {
      var o = db.one("select * from jq_outing where id=?", str(j, "outingId"));
      String user = str(o, "ownerId");
      var ctx = j.hasNonNull("checkpoint") ? (ObjectNode) j.get("checkpoint") : trips.snapshot(o);
      ctx.put("deadline", str(j, "deadline")).put("jobId", job).put("attempt", attempt);
      if (j.path("policyVersion").asInt() < 4)
        LivePlanning.fail(ctx, "RESTART_REQUIRED", "规划规则已更新，请重新提交");
      var permissions = (ObjectNode) ctx.path("permissions");
      for (var c : db.rows("select * from jq_consent where owner_id=?", user))
        if (!c.path("allowed").asBoolean()) permissions.put(str(c, "scope"), false);
      if (permissions.path("memory").asBoolean()
          && db.count(
                  "select count(*) from jq_consent where owner_id=? and scope='memory' and"
                      + " allowed=true",
                  user)
              == 1) {
        try {
          PreferenceRecall.load(db, user, ctx, embeddings);
        } catch (IllegalStateException failed) {
          LivePlanning.fail(ctx, "MEMORY_UNAVAILABLE", "授权记忆读取失败，未生成方案");
        }
      } else if (permissions.path("memory").asBoolean()) {
        LivePlanning.fail(ctx, "MEMORY_DENIED", "请先开启个人记忆或取消本次使用");
      } else ctx.remove(List.of("memory", "memoryMatches", "memoryAvoid", "memoryDefaults"));
      var started = System.nanoTime();
      var x = ctx.has("failure") ? ctx : agent.run(ctx);
      var usage = x.putObject("usage");
      for (var row :
          db.rows(
              "select provider,count(*) as calls from jq_tool_call where job_id=? group by"
                  + " provider",
              job)) usage.put(str(row, "provider"), row.path("calls").asInt());
      io.micrometer.core.instrument.Metrics.timer(
              "jiaqi.planning.duration", "outcome", x.path("outcome").asText("QUESTION"))
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
      io.micrometer.core.instrument.Metrics.counter("jiaqi.planning.rounds")
          .increment(x.path("round").asInt());
      io.micrometer.core.instrument.Metrics.counter("jiaqi.model.tokens")
          .increment(x.path("tokens").asLong());
      db.tx.executeWithoutResult(
          t -> {
            var owner = db.one("select * from jq_owner where id=? for update", user);
            var latest = db.outing(user, oid(o), true);
            if (db.rows(
                    "select id from jq_planning_job where id=? and attempts=? and state='RUNNING'"
                        + " and lease_until>current_timestamp and deadline>current_timestamp for"
                        + " update",
                    job,
                    attempt)
                .isEmpty()) return;
            String state =
                x.has("failure") ? "FAILED" : x.has("question") ? "WAITING_INPUT" : "SUCCEEDED";
            var res =
                obj(
                    "message",
                    x.get("failure"),
                    "adjustments",
                    x.get("adjustments"),
                    "question",
                    x.get("question"),
                    "outcome",
                    x.get("outcome"),
                    "issues",
                    x.get("issues"),
                    "usage",
                    usage,
                    "warnings",
                    x.get("warnings"),
                    "evidence",
                    x.get("evidence"),
                    "trace",
                    x.get("trace"),
                    "rounds",
                    x.path("round").asInt(),
                    "modelTokens",
                    x.path("tokens").asLong(),
                    "impacts",
                    x.get("impacts"),
                    "tools",
                    x.get("tools"));
            if (!current(j, latest, owner)) {
              state = "STALE";
              res = obj();
            } else if (state.equals("SUCCEEDED"))
              for (var p : x.path("candidates")) {
                trips.savePlan(oid(o), job, (ObjectNode) p);
                res.withArray("candidates")
                    .add(
                        ((ObjectNode) p)
                            .deepCopy()
                            .without(List.of("stops", "legs", "tools", "links", "trace")));
              }
            db.update(
                "update jq_planning_job set state=?,result=@json where id=?", state, res, job);
            if (state.equals("SUCCEEDED")
                && x.path("requestType").asText().equals("REVIEW")
                && !x.path("impacts").isEmpty())
              db.update("update jq_outing set needs_attention=true where id=?", oid(o));
            if (state.equals("SUCCEEDED"))
              db.update(
                  "insert into jq_outbox(id,outing_id,kind) values(?,?,'RESULT')", id(), oid(o));
            db.event(job, state);
          });
    } catch (Exception e) {
      log.warn("Job {} attempt {} interrupted ({})", job, attempt, e.getClass().getSimpleName());
      db.update(
          "update jq_planning_job set lease_until=current_timestamp where id=? and attempts=? and"
              + " state='RUNNING'",
          job,
          attempt);
    } finally {
      heartbeat.cancel(false);
    }
  }

  @Scheduled(fixedDelay = 15000)
  void tick() {
    for (var r :
        db.rows(
            "select r.id,r.plan_id,r.kind,o.owner_id,o.id as outing_id from jq_reminder r join"
                + " jq_outing o on o.active_plan_id=r.plan_id where r.state='PENDING' and"
                + " r.due_at<=current_timestamp limit 50")) {
      db.tx.executeWithoutResult(
          t -> {
            String user = str(r, "ownerId"), out = str(r, "outingId");
            var owners = db.rows("select * from jq_owner where id=? for update", user);
            if (owners.isEmpty()) return;
            var o = db.outing(user, out, true);
            if (!Objects.equals(str(r, "planId"), str(o, "activePlanId")) || ended(o)) return;
            if (db.update(
                    "update jq_reminder set state='EXPIRED' where id=? and state='PENDING'", oid(r))
                == 0) return;
            if ("REVIEW".equals(str(r, "kind"))
                && db.count(
                        "select count(*) from jq_consent where owner_id=? and"
                            + " scope='backgroundReview' and allowed=true",
                        user)
                    > 0
                && db.count(
                        "select count(*) from jq_planning_job where outing_id=? and state in"
                            + " ('QUEUED','RUNNING','WAITING_INPUT')",
                        out)
                    == 0) {
              trips.submit(
                  owners.getFirst(),
                  o,
                  obj("type", "REVIEW", "basePlanId", str(r, "planId")),
                  false);
            }
            db.update(
                "insert into jq_outbox(id,outing_id,kind) values(?,?,?)",
                oid(r),
                out,
                str(r, "kind"));
          });
    }
  }

  @Scheduled(fixedDelay = 3600000)
  void clean() {
    db.update("delete from jq_challenge where expires_at<current_timestamp");
    db.update("delete from jq_session where expires_at<current_timestamp");
    db.update("delete from jq_idempotency where created_at<?", now().minusDays(30));
    db.tx.executeWithoutResult(
        t -> {
          for (var u :
              db.rows(
                  "select id from jq_owner where email is null and created_at<? and not"
                      + " exists(select 1 from jq_session s where s.owner_id=jq_owner.id) limit 100"
                      + " for update",
                  now().minusDays(31))) db.closeOwner(oid(u));
        });
    db.tx.executeWithoutResult(
        t -> {
          for (var o :
              db.rows(
                  "select id,owner_id from jq_outing where updated_at<? limit 100 for update",
                  now().minusDays(180))) db.erase(str(o, "ownerId"), oid(o));
        });
    db.update("delete from jq_outbox where state='ACKNOWLEDGED' and next_at<?", now().minusDays(7));
  }
}
