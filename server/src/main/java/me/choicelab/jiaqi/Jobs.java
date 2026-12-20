package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Planner.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Jobs {
  private static final Logger log = LoggerFactory.getLogger(Jobs.class);
  static final long DAY = 86400000L;
  private final JdbcTemplate db;
  private final Planner planner;
  private final MeterRegistry metrics;
  private final ObjectMapper json;
  private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  private final Semaphore slots = new Semaphore(6);

  Jobs(JdbcTemplate db, Planner planner, ObjectMapper json, MeterRegistry metrics) {
    this.metrics = metrics;
    this.db = db;
    this.planner = planner;
    this.json = json;
  }

  @Scheduled(fixedDelay = 650)
  void dispatch() {
    int count = slots.availablePermits();
    if (count == 0) return;
    long now = System.currentTimeMillis();
    var ids =
        db.queryForList(
            "select id from outings where phase in ('queued','working') and lease<? order by"
                + " created limit ?",
            String.class,
            now,
            count);
    for (String id : ids) {
      if (!slots.tryAcquire()) return;
      long lease = now + 240000;
      try {
        if (db.update(
                "update outings set phase='working', attempts=attempts+1,lease=? where id=? and"
                    + " phase in ('queued','working') and lease<?",
                lease,
                id,
                now)
            != 1) {
          slots.release();
          continue;
        }
        pool.submit(
            () -> {
              try {
                execute(id, lease);
              } finally {
                slots.release();
              }
            });
      } catch (RuntimeException e) {
        slots.release();
        throw e;
      }
    }
  }

  void execute(String id, long lease) {
    var started = Timer.start(metrics);
    String outcome = "failed";
    try {
      String body =
          db.queryForObject(
              "select request from outings where id=? and attempts<=3", String.class, id);
      var plan = planner.run(json.readValue(body, Request.class), id);
      db.update(
          "update outings set phase='done',result=? where id=? and lease=?",
          json.writeValueAsString(plan),
          id,
          lease);
      outcome = plan.stops().isEmpty() ? "infeasible" : "planned";
      if (plan.rounds() > 1) metrics.counter("jiaqi.replans").increment();
      if (plan.stops().stream().anyMatch(s -> s.walk() > 0 && !s.measured()))
        metrics.counter("jiaqi.estimated").increment();
    } catch (Exception e) {
      log.warn("Planning job {} failed ({})", id, e.getClass().getSimpleName());
      db.update("update outings set phase='failed' where id=? and lease=?", id, lease);
    } finally {
      started.stop(metrics.timer("jiaqi.planning", "outcome", outcome));
    }
  }

  @Scheduled(fixedDelay = 3600000)
  void cleanup() {
    long now = System.currentTimeMillis();
    db.update("delete from outings where created<?", now - 30 * DAY);
    db.update("update outings set share_key=null,expires=null where expires<?", now);
  }

  @PreDestroy
  void shutdown() {
    pool.shutdownNow();
  }
}
