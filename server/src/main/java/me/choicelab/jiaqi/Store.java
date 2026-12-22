package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
class Migrations {
  @Bean
  FlywayConfigurationCustomizer snapshotColumn(Environment env) {
    String url = env.getRequiredProperty("spring.datasource.url");
    boolean pg = url.startsWith("jdbc:postgresql:");
    if (!pg
        && (env.matchesProfiles("render", "prod")
            || env.getProperty("COOKIE_SECURE", Boolean.class, false)))
      throw new IllegalStateException("Production requires PostgreSQL");
    return cfg -> cfg.placeholders(Map.of("snapshot", pg ? "jsonb" : "text"));
  }
}

@Component
class Store {
  static final ZoneId WH = Planner.ZONE;
  static final ObjectMapper JSON =
      new ObjectMapper()
          .findAndRegisterModules()
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
  final JdbcTemplate db;
  final TransactionTemplate tx;
  final boolean pg;

  Store(JdbcTemplate db, TransactionTemplate tx, Environment env) {
    this.db = db;
    this.tx = tx;
    pg = env.getRequiredProperty("spring.datasource.url").startsWith("jdbc:postgresql:");
  }

  static String id() {
    return UUID.randomUUID().toString();
  }

  static String hash(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static ObjectNode obj(Object... kv) {
    ObjectNode o = JSON.createObjectNode();
    for (int i = 0; i < kv.length; i += 2) o.set(kv[i].toString(), JSON.valueToTree(kv[i + 1]));
    return o;
  }

  static ObjectNode parse(String s) {
    try {
      return s == null ? obj() : (ObjectNode) JSON.readTree(s);
    } catch (Exception e) {
      throw new IllegalStateException("Invalid snapshot");
    }
  }

  static String canonical(JsonNode n) {
    if (n.isObject()) {
      var m = new TreeMap<String, String>();
      n.fields().forEachRemaining(e -> m.put(e.getKey(), canonical(e.getValue())));
      return JSON.valueToTree(m).toString();
    }
    if (n.isArray()) {
      var a = JSON.createArrayNode();
      n.forEach(v -> a.add(canonical(v)));
      return a.toString();
    }
    return n.toString();
  }

  static class Problem extends RuntimeException {
    final int status;
    final String code;
    long revision;

    Problem(int status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }
  }

  static void check(boolean ok, String msg) {
    if (!ok) throw new Problem(422, "INVALID_INPUT", msg);
  }

  static String required(JsonNode n, String field, int len) {
    var v = n.path(field);
    check(v.isTextual() && !v.asText().isBlank() && v.asText().length() <= len, "请检查 " + field);
    return v.asText().strip();
  }

  static long amount(JsonNode n) {
    check(
        n.isIntegralNumber() && n.canConvertToLong() && n.asLong() >= 0 && n.asLong() <= 1000000000,
        "金额须为非负整数分");
    return n.asLong();
  }

  static OffsetDateTime time(String s) {
    try {
      return OffsetDateTime.parse(s).atZoneSameInstant(WH).toOffsetDateTime();
    } catch (Exception e) {
      throw new Problem(422, "TIME", "请填写带时区的时间");
    }
  }

  static OffsetDateTime now() {
    return OffsetDateTime.now(WH);
  }

  int update(String sql, Object... args) {
    for (int i = 0; i < args.length; i++) if (args[i] instanceof JsonNode v) args[i] = v.toString();
    return db.update(sql.replace("@json", pg ? "cast(? as jsonb)" : "?"), args);
  }

  List<ObjectNode> rows(String sql, Object... args) {
    return db.query(
        sql,
        (rs, row) -> {
          var n = obj();
          var meta = rs.getMetaData();
          for (int i = 1; i <= meta.getColumnCount(); i++) {
            var key = meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            key =
                java.util.regex.Pattern.compile("_([a-z])")
                    .matcher(key)
                    .replaceAll(m -> m.group(1).toUpperCase(Locale.ROOT));
            if (rs.getObject(i) == null) n.putNull(key);
            else if (Set.of("payload", "result", "checkpoint").contains(key))
              n.set(key, parse(rs.getString(i)));
            else if (meta.getColumnType(i) == java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
              n.put(
                  key,
                  rs.getObject(i, OffsetDateTime.class)
                      .atZoneSameInstant(WH)
                      .toOffsetDateTime()
                      .toString());
            else n.set(key, JSON.valueToTree(rs.getObject(i)));
          }
          return n;
        },
        args);
  }

  ObjectNode one(String sql, Object... args) {
    return rows(sql, args).stream()
        .findFirst()
        .orElseThrow(() -> new Problem(404, "NOT_FOUND", "记录不存在或已删除"));
  }

  int count(String sql, Object... args) {
    return db.queryForObject(sql, Integer.class, args);
  }

  ObjectNode outing(String owner, String id, boolean lock) {
    return one(
        "select * from jq_outing where id=? and owner_id=?" + (lock ? " for update" : ""),
        id,
        owner);
  }

  void event(String job, String stage) {
    update(
        "insert into jq_job_event(job_id,stage,state) select id,?,state from jq_planning_job where"
            + " id=?",
        stage,
        job);
  }

  void stale(String outing) {
    for (var j :
        rows(
            "select id from jq_planning_job where outing_id=? and state in"
                + " ('QUEUED','RUNNING','WAITING_INPUT') for update",
            outing)) {
      String id = j.path("id").asText();
      update("update jq_planning_job set state='STALE' where id=?", id);
      event(id, "STALE");
    }
  }

  void erase(String user, String outing) {
    update("update jq_outing set active_plan_id=null where owner_id=? and id=?", user, outing);
    update(
        "update jq_plan_version set parent_id=null where outing_id=? and exists(select 1 from"
            + " jq_outing where id=? and owner_id=?)",
        outing,
        outing,
        user);
    update("delete from jq_outing where id=? and owner_id=?", outing, user);
  }

  void closeOwner(String user) {
    for (var o : rows("select id from jq_outing where owner_id=? for update", user))
      erase(user, o.path("id").asText());
    update("delete from jq_owner where id=?", user);
  }

  void seed() {
    for (var p : Catalog.ALL)
      if (count("select count(*) from jq_place where id=?", p.id()) == 0)
        try {
          update("insert into jq_place values(?,?,?,'GCJ-02')", p.id(), "武汉", p.name());
        } catch (org.springframework.dao.DuplicateKeyException ignored) {
        }
  }

  @org.springframework.context.event.EventListener(
      org.springframework.boot.context.event.ApplicationReadyEvent.class)
  void startup() {
    seed();
  }
}
