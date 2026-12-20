package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Planner.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class Api {
  record Job(
      String id,
      long created,
      String phase,
      Brief brief,
      Plan plan,
      boolean shared,
      int reaction,
      String stage) {}

  record Create(UUID id, Brief brief, UUID parent, String replace, boolean memory) {}

  record PublicPlan(String area, String date, int cost, List<Stop> stops) {}

  private final JdbcTemplate db;
  private final ObjectMapper json;
  private final Tools tools;
  private final Guard guard;
  private final Planner planner;

  Api(JdbcTemplate db, ObjectMapper json, Tools tools, Guard guard, Planner planner) {
    this.planner = planner;
    this.db = db;
    this.json = json;
    this.tools = tools;
    this.guard = guard;
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<?> invalid(IllegalArgumentException e) {
    return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
  }

  @GetMapping("/config")
  Map<String, Boolean> config() {
    return tools.capabilities();
  }

  private static ResponseStatusException missing() {
    return new ResponseStatusException(HttpStatus.NOT_FOUND);
  }

  private List<Job> list(String owner, String id) {
    long now = System.currentTimeMillis();
    String sql =
        "select * from outings where owner_id=? and created>? "
            + (id == null ? "order by created desc limit 40" : "and id=?");
    long cutoff = now - 30 * Jobs.DAY;
    return db.query(
        sql,
        (rs, n) -> {
          try {
            String result = rs.getString("result");
            return new Job(
                rs.getString("id"),
                rs.getLong("created"),
                rs.getString("phase"),
                json.readValue(rs.getString("request"), Request.class).brief(),
                result == null ? null : json.readValue(result, Plan.class),
                rs.getLong("expires") > now,
                rs.getInt("reaction"),
                "working".equals(rs.getString("phase")) ? planner.stage(rs.getString("id")) : null);
          } catch (Exception e) {
            throw new IllegalStateException("Invalid stored plan");
          }
        },
        id == null ? new Object[] {owner, cutoff} : new Object[] {owner, cutoff, id});
  }

  @GetMapping("/jobs")
  List<Job> history(@RequestAttribute String owner) {
    return list(owner, null);
  }

  @GetMapping("/jobs/{id}")
  Job get(@RequestAttribute String owner, @PathVariable UUID id) {
    return list(owner, id.toString()).stream().findFirst().orElseThrow(Api::missing);
  }

  @PostMapping("/jobs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Job create(@RequestAttribute String owner, @RequestBody Create c) throws Exception {
    if (c.id == null || c.brief == null) throw new IllegalArgumentException("缺少规划信息。");
    String key = c.id.toString();
    var existing = list(owner, key);
    if (!existing.isEmpty()) return existing.getFirst();
    c.brief.validate();
    List<String> keep = new ArrayList<>(),
        skip = new ArrayList<>(),
        liked = new ArrayList<>(),
        disliked = new ArrayList<>();
    Map<String, String> locked = new HashMap<>();
    if (c.parent != null) {
      var previous = get(owner, c.parent);
      if (previous.plan == null || !previous.brief.equals(c.brief))
        throw new IllegalArgumentException("条件已变化，请重新规划。");
      for (var p : previous.plan.stops()) {
        if (p.id().equals(c.replace)) skip.add(p.id());
        else {
          keep.add(p.id());
          if (!Catalog.find(p.id()).name().equals(p.name())) locked.put(p.id(), p.name());
        }
      }
      if (skip.size() != 1) throw new IllegalArgumentException("请选择要更换的站点。");
    }
    if (c.memory)
      for (var j : history(owner)) {
        if (j.plan == null || j.reaction == 0) continue;
        for (var p : j.plan.stops())
          if (!liked.contains(p.type()) && !disliked.contains(p.type()))
            (j.reaction > 0 ? liked : disliked).add(p.type());
      }
    if (db.queryForObject(
            "select count(*) from outings where phase in ('queued','working')", Integer.class)
        >= 60) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
    var request = new Request(c.brief, keep, skip, liked, disliked, locked);
    try {
      db.update(
          "insert into outings(id,owner_id,created,phase,request) values(?,?,?,'queued',?)",
          key,
          owner,
          System.currentTimeMillis(),
          json.writeValueAsString(request));
    } catch (DuplicateKeyException e) {
      if (list(owner, key).isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }
    return get(owner, c.id);
  }

  @DeleteMapping("/jobs/{id}")
  void delete(@RequestAttribute String owner, @PathVariable UUID id) {
    db.update("delete from outings where owner_id=? and id=?", owner, id.toString());
  }

  @DeleteMapping("/jobs")
  void clear(@RequestAttribute String owner) {
    db.update("delete from outings where owner_id=?", owner);
  }

  @PostMapping("/jobs/{id}/feedback/{vote}")
  void feedback(@RequestAttribute String owner, @PathVariable UUID id, @PathVariable int vote) {
    if (vote < -1 || vote > 1) throw new IllegalArgumentException("无效评价。");
    if (db.update(
            "update outings set reaction=? where owner_id=? and id=? and phase='done'",
            vote,
            owner,
            id.toString())
        == 0) throw missing();
  }

  @PostMapping("/jobs/{id}/share")
  Map<String, String> share(@RequestAttribute String owner, @PathVariable UUID id) {
    var j = get(owner, id);
    if (j.plan == null || j.plan.stops().isEmpty()) throw missing();
    String token = guard.token();
    long expires = Math.min(j.created + 30 * Jobs.DAY, System.currentTimeMillis() + 7 * Jobs.DAY);
    if (db.update(
            "update outings set share_key=?,expires=? where owner_id=? and id=?",
            token,
            expires,
            owner,
            id.toString())
        != 1) throw missing();
    return Map.of("key", token);
  }

  @DeleteMapping("/jobs/{id}/share")
  void revoke(@RequestAttribute String owner, @PathVariable UUID id) {
    db.update(
        "update outings set share_key=null,expires=null where owner_id=? and id=?",
        owner,
        id.toString());
  }

  @PostMapping("/shared")
  PublicPlan shared(@RequestBody Map<String, String> body) throws Exception {
    var results =
        db.queryForList(
            "select result from outings where share_key=? and expires>?",
            String.class,
            body.get("key"),
            System.currentTimeMillis());
    if (results.isEmpty()) throw missing();
    var plan = json.readValue(results.getFirst(), Plan.class);
    return new PublicPlan(plan.area(), plan.date().toString(), plan.cost(), plan.stops());
  }
}
