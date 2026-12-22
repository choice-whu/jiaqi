package me.choicelab.jiaqi;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Gateway.*;
import static me.choicelab.jiaqi.Solver.*;
import static me.choicelab.jiaqi.Store.*;

import com.alibaba.cloud.ai.graph.*;
import com.alibaba.cloud.ai.graph.state.strategy.ReplaceStrategy;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;

@Component
class TripAgent {
  final Gateway gateway;
  final Store db;
  final CompiledGraph graph;
  final Research research;

  static String searchWarning(JsonNode call) {
    return switch (call.path("status").asText()) {
      case "OK" -> call.path("resultCount").asInt(-1) == 0 ? "本次搜索没有找到相关网页，未据此确认入场。" : "";
      case "QUOTA_EXCEEDED" -> "网页搜索已达调用上限，稍后再试。";
      case "DENIED" -> "本次未授权网页搜索。";
      default -> "网页搜索暂时不可用，请稍后重试或自行核实。";
    };
  }

  static final List<String> STEPS =
      List.of("UNDERSTAND", "DECIDE", "ACT", "DISCOVER", "ROUTE", "SOLVE", "VALIDATE", "OBSERVE");

  TripAgent(Gateway gateway, Store db) throws Exception {
    this.gateway = gateway;
    this.db = db;
    this.research = new Research(gateway);
    var g = new StateGraph(() -> Map.of("data", new ReplaceStrategy()));
    var destinations = new HashMap<String, String>();
    for (var step : STEPS) {
      destinations.put(step, step);
      g.addNode(
          step, node_async(s -> runNode(step, parse(s.value("data", String.class).orElseThrow()))));
    }
    destinations.put("END", StateGraph.END);
    g.addEdge(StateGraph.START, "UNDERSTAND");
    for (var step : STEPS)
      g.addConditionalEdges(
          step,
          edge_async(s -> parse(s.value("data", String.class).orElseThrow()).path("next").asText()),
          destinations);
    graph = g.compile();
  }

  ObjectNode run(ObjectNode x) throws Exception {
    return parse(
        graph
            .invoke(Map.of("data", x.toString()))
            .orElseThrow()
            .value("data", String.class)
            .orElseThrow());
  }

  Map<String, Object> runNode(String step, ObjectNode x) throws Exception {
    if (!x.path("next").asText("UNDERSTAND").equals(step)) return Map.of("data", x.toString());
    String job = x.path("jobId").asText();
    if (db.count(
            "select count(*) from jq_planning_job where id=? and state='RUNNING' and attempts=? and"
                + " deadline>current_timestamp",
            job,
            x.path("attempt").asInt())
        != 1) throw new CancellationException();
    x.put("next", step.equals("OBSERVE") ? "END" : STEPS.get(STEPS.indexOf(step) + 1));
    switch (step) {
      case "DECIDE" -> research.decide(x);
      case "ACT" -> research.act(x);
      case "OBSERVE" -> observe(x);
      case "UNDERSTAND" -> understand(x);
      case "DISCOVER" -> discover(x);
      case "ROUTE" -> route(x);
      case "SOLVE" -> {
        research.checkShortlist(x);
        solveAll(x);
      }
      case "VALIDATE" -> validateAll(x);
    }
    if (x.has("question") || x.has("failure")) x.put("next", "END");
    db.tx.executeWithoutResult(
        t -> {
          if (db.update(
                  "update jq_planning_job set checkpoint=@json where id=? and attempts=? and"
                      + " state='RUNNING' and deadline>current_timestamp and"
                      + " lease_until>current_timestamp",
                  x,
                  job,
                  x.path("attempt").asInt())
              != 1) throw new CancellationException();
          db.event(job, step);
        });
    return Map.of("data", x.toString());
  }

  static List<String> strings(JsonNode n) {
    var out = new ArrayList<String>();
    n.forEach(v -> out.add(v.asText()));
    return out;
  }

  static ObjectNode brief(ObjectNode x) {
    return (ObjectNode) x.path("brief");
  }

  static void ask(ObjectNode x, String field, String question, List<String> choices) {
    x.set("question", obj("id", id(), "field", field, "message", question, "options", choices));
  }

  static String ref(JsonNode v) {
    return v.path("placeRef").asText("");
  }

  static boolean round(JsonNode b) {
    return b.path("scope").asText().equals("ROUND_TRIP");
  }

  static long seconds(JsonNode b, String field) {
    return b.hasNonNull(field) ? time(b.get(field).asText()).toEpochSecond() : 0;
  }

  static OffsetDateTime date(long t) {
    return Instant.ofEpochSecond(t).atZone(WH).toOffsetDateTime();
  }

  static void validateBrief(ObjectNode b, boolean ongoing) {
    check(
        b.path("city").asText("武汉").equals("武汉")
            && b.path("zone").asText("Asia/Shanghai").equals("Asia/Shanghai"),
        "目前只覆盖武汉，暂不能核实其他城市");
    check(
        Set.of("ROUND_TRIP", "ACTIVITY_ONLY").contains(b.path("scope").asText("ACTIVITY_ONLY")),
        "请确认活动范围");
    for (String k : List.of("partySize", "count", "maxWalkMinutesPerLeg", "meetBufferMin"))
      if (b.has(k)) check(b.get(k).isInt(), "请填写整数 " + k);
    for (String k : List.of("locks", "must", "exclude", "preferences", "modes"))
      if (b.has(k)) check(b.get(k).isArray() && b.get(k).size() <= 24, "请检查 " + k);
    if (b.hasNonNull("meetNotBefore") && b.hasNonNull("departAt"))
      check(
          time(b.path("meetNotBefore").asText())
              .toLocalDate()
              .equals(time(b.path("departAt").asText()).toLocalDate()),
          "集合必须在出发当天");
    if (b.has("budget"))
      check(
          b.get("budget").isObject()
              && !(b.at("/budget/amountFen").isIntegralNumber()
                  && b.at("/budget/unlimited").asBoolean()),
          "请确认预算口径");
    int size = b.path("partySize").asInt(2);
    check(
        (size == 1 || size == 2) && b.path("count").asInt(2) >= 1 && b.path("count").asInt(2) <= 6,
        "限 1–2 人，1–6 站");
    if (b.hasNonNull("area"))
      check(ALL.stream().anyMatch(p -> p.area().equals(b.path("area").asText())), "暂未覆盖这个片区");
    if (b.hasNonNull("departAt")) {
      var start = time(b.path("departAt").asText());
      check(
          !start.toLocalDate().isBefore(now().toLocalDate())
              && !start.toLocalDate().isAfter(now().toLocalDate().plusDays(14))
              && (ongoing || !start.isBefore(now().minusSeconds(1))),
          "请选今天至 14 天内的有效出发时间");
      if (b.hasNonNull("latestArrival")) {
        var end = time(b.path("latestArrival").asText());
        check(
            end.isAfter(start) && end.toLocalDate().equals(start.toLocalDate()), "出发和结束须在同一天且顺序正确");
      }
    }
    var budget = b.path("budget");
    if (budget.hasNonNull("amountFen")) amount(budget.get("amountFen"));
    check(budget.path("currency").asText("CNY").equals("CNY"), "只支持人民币");
    check(
        b.path("maxWalkMinutesPerLeg").asInt(30) >= 0
            && b.path("maxWalkMinutesPerLeg").asInt(30) <= 720,
        "请检查步行上限");
    check(
        b.path("meetBufferMin").asInt() >= 0 && b.path("meetBufferMin").asInt() <= 180, "请检查集合缓冲");
    check(b.path("note").asText().length() <= 300, "请精简描述");
    for (String mode : strings(b.path("modes")))
      check(Set.of("TRANSIT", "WALK").contains(mode), "不支持该交通方式");
    for (String k : List.of("origin", "returnTo")) check(ref(b.path(k)).length() <= 80, "请精简地点");
    for (var l : b.path("locks")) {
      check(
          (ALL.stream().anyMatch(p -> p.id().equals(ref(l))) || ref(l).matches("m[0-9a-f]{16}"))
              && Set.of("PLACE", "TIME", "USER_RESERVED").contains(l.path("kind").asText()),
          "请选用发现页的地点和锁类型");
      if (!l.path("kind").asText().equals("PLACE")) {
        var fixed = time(l.path("start").asText());
        if (b.hasNonNull("departAt"))
          check(
              fixed.toLocalDate().equals(time(b.path("departAt").asText()).toLocalDate()),
              "预约必须在出发当天");
      }
      check(
          l.path("durationMin").asInt(60) > 0 && l.path("durationMin").asInt(60) <= 720, "请检查预约时长");
    }
  }

  void understand(ObjectNode x) {
    var b = brief(x);
    String note = b.path("note").asText();
    if (!b.hasNonNull("area"))
      ALL.stream()
          .map(Place::area)
          .filter(note::contains)
          .findFirst()
          .ifPresent(a -> b.put("area", a));
    if (!b.hasNonNull("area")) {
      ask(x, "area", "想在哪个片区活动？", ALL.stream().map(Place::area).distinct().toList());
      return;
    }
    for (String k : List.of("departAt", "latestArrival"))
      if (!b.hasNonNull(k)) {
        ask(x, k, k.equals("departAt") ? "何时出发？" : "最晚几点结束？", List.of());
        return;
      }
    if (!b.at("/budget/amountFen").isIntegralNumber() && !b.at("/budget/unlimited").asBoolean()) {
      ask(x, "budget", "总预算多少？可选择不限。", List.of("不限", "200", "300"));
      return;
    }
    if (round(b))
      for (String k : List.of("origin", "returnTo"))
        if (ref(b.path(k)).isBlank()) {
          ask(x, k, k.equals("origin") ? "从哪里出发？" : "回到哪里？也可以改为只安排集合后。", List.of());
          return;
        }
    var tags = new LinkedHashSet<>(strings(b.path("preferences")));
    if (note.contains("只去室内") || note.contains("只选室内")) b.put("indoor", true);
    if (!b.has("maxWalkMinutesPerLeg")) {
      var walk =
          java.util.regex.Pattern.compile("(?:每段|单段)(?:步行)?不超过\\s*(\\d{1,3})\\s*分钟").matcher(note);
      if (walk.find())
        b.put("maxWalkMinutesPerLeg", Math.min(720, Integer.parseInt(walk.group(1))));
    }
    var safe = new ArrayList<String>();
    for (String word :
        List.of(
            "散步", "咖啡", "美食", "书店", "看展", "拍照", "下雨", "安静", "室内", "附近", "少走路", "展览", "晚餐", "喝茶",
            "看书", "逛街", "营业", "预约")) {
      if (note.contains(word) && !note.contains("不要" + word) && !note.contains("不想" + word)) {
        safe.add(word);
        if (TYPES.contains(word)) tags.add(word);
      }
    }
    if (safe.contains("展览")) tags.add("看展");
    if (safe.contains("晚餐")) tags.add("美食");
    if (safe.contains("看书")) tags.add("书店");
    if (safe.contains("少走路")) x.put("strategy", "少走路");
    var avoided = strings(x.path("memoryAvoid"));
    avoided.removeAll(tags);
    for (var key : strings(b.path("must"))) if (known(x, key)) avoided.remove(place(x, key).type());
    for (var lock : b.path("locks"))
      if (known(x, ref(lock))) avoided.remove(place(x, ref(lock)).type());
    x.set("avoidApplied", JSON.valueToTree(avoided));
    x.set("explicit", JSON.valueToTree(tags));
    tags.addAll(strings(x.path("memory")));
    x.set("tags", JSON.valueToTree(tags));
    for (var stop : x.at("/previous/stops")) {
      String k = ref(stop);
      if (stop.hasNonNull("definition")) x.withObject("/dictionary").set(k, stop.get("definition"));
      if (OpenMap.osm(stop.path("poiId").asText()) && stop.hasNonNull("mapDataAt"))
        x.withObject("/previousMapTimes").set(k, stop.get("mapDataAt"));
      if (x.path("actual").has(k)
          && !stop.path("estimated").asBoolean()
          && stop.hasNonNull("lng")
          && !ownerStop(x, k))
        x.withObject("/places")
            .set(
                k,
                obj(
                    "poiId",
                    stop.get("poiId"),
                    "name",
                    stop.get("name"),
                    "address",
                    stop.get("address"),
                    "point",
                    obj("lng", stop.get("lng"), "lat", stop.get("lat"))));
    }
    x.putObject("matrix");
    if (!LivePlanning.ready(x, gateway.tools)) return;
    if (x.has("currentPlace")) {
      var hit =
          gateway.call(
              x, "AMAP", "current", () -> gateway.resolve(x.path("currentPlace").asText(), null));
      if (hit != null) x.withObject("/places").set("current", JSON.valueToTree(hit));
      x.withObject("/resolved").put("current", true);
    }
  }

  static boolean known(ObjectNode x, String k) {
    return x.path("dictionary").has(k) || ALL.stream().anyMatch(p -> p.id().equals(k));
  }

  static Place place(ObjectNode x, String k) {
    return x.path("dictionary").has(k)
        ? JSON.convertValue(x.path("dictionary").get(k), Place.class)
        : find(k);
  }

  static boolean ownerStop(ObjectNode x, String k) {
    for (var s : x.at("/previous/stops"))
      if (k.equals(ref(s))) return s.path("ownerLocation").asBoolean();
    return false;
  }

  void observe(ObjectNode x) {
    var candidates = x.path("candidates");
    boolean feasible = !candidates.isEmpty(),
        pass = feasible && candidates.path(0).path("validation").asText().equals("PASS");
    var old = x.path("previous");
    var impacts = x.putArray("impacts");
    if (old.has("planId")) {
      if (!feasible) impacts.add("没有满足新条件的行程");
      if (x.has("rain") && x.path("rain").asBoolean() != old.path("rain").asBoolean())
        impacts.add("降雨预报变化");
      if (x.has("closed")) impacts.add("已确认关门");
      if (x.path("delayMinutes").asInt() > 0)
        impacts.add("延误 " + x.path("delayMinutes").asInt() + " 分钟");
      for (var s : old.path("stops")) {
        var k = ref(s);
        if (x.path("actual").has(k)) continue;
        var facts = x.path("facts").path(k);
        if (facts.path("closed").asBoolean() || !facts.path("conflicts").isEmpty())
          impacts.add(s.path("name").asText() + " 开放信息变化或冲突");
        if (facts.has("ticketFen")
            && facts.path("ticketFen").asLong() * brief(x).path("partySize").asInt(2)
                != s.path("costFen").asLong()) impacts.add(s.path("name").asText() + " 费用变化");
      }
      if (feasible) {
        var best = candidates.path(0);
        if (!best.path("finishAt").equals(old.path("finishAt"))) impacts.add("预计结束时间变化");
        if (!best.at("/costFen/lower").equals(old.at("/costFen/lower"))) impacts.add("花费变化");
      }
    }
    int round = x.path("round").asInt();
    x.withArray("trace")
        .add(
            obj(
                "round",
                round,
                "actor",
                "VALIDATOR",
                "tool",
                "solve",
                "observation",
                pass ? "PASS" : feasible ? "UNKNOWN" : "NO_SOLUTION",
                "count",
                candidates.size()));
    var warnings = x.putArray("warnings");
    for (var flag : List.of("web", "model", "map", "weather"))
      if (x.at("/permissions/" + flag).asBoolean() && !research.enabled(x, flag))
        warnings.add(
            switch (flag) {
              case "web" -> "未配置网页检索";
              case "model" -> "未配置 DeepSeek";
              case "map" -> "未配置地图服务，路线待确认";
              default -> "未配置天气服务";
            });
    var searchWarnings = new HashSet<String>();
    for (var call : x.path("tools")) {
      var provider = call.path("provider").asText();
      if ("BRAVE".equals(provider)) {
        var warning = searchWarning(call);
        if (!warning.isEmpty() && searchWarnings.add(warning)) warnings.add(warning);
      }
      if ("TLS_FAILURE".equals(call.path("errorCode").asText()))
        warnings.add(provider + " 连接的证书校验失败，未使用该结果。");
      if ("AMAP".equals(provider) && !"OK".equals(call.path("status").asText()))
        warnings.add("部分地图查询失败，缺少路线的路段须另行核实。");
    }
    x.path("facts")
        .fields()
        .forEachRemaining(
            e -> {
              if (e.getValue().path("closed").asBoolean())
                warnings.add(place(x, e.getKey()).name() + " 有闭馆信息，已避开");
              if (!e.getValue().path("conflicts").isEmpty())
                warnings.add(place(x, e.getKey()).name() + " 官网信息冲突，不能据此确认入场");
            });
    boolean more =
        research.menu(x).stream().anyMatch(a -> !a.name().equals("optimize") || !feasible);
    if (round < 3
        && Research.remaining(x) > 18
        && !pass
        && !(feasible
            && LivePlanning.covered(x, candidates.path(0))
            && x.path("issues").isEmpty()
            && x.path("facts").findValues("conflicts").stream().allMatch(JsonNode::isEmpty))
        && more
        && x.path("modelCalls").asInt() < 3) x.put("next", "DECIDE");
    else LivePlanning.finish(x);
    for (var p : candidates) {
      ((ObjectNode) p).set("trace", x.get("trace"));
      ((ObjectNode) p).set("impacts", impacts);
    }
  }

  static JsonNode lock(JsonNode b, String id) {
    for (var l : b.path("locks")) if (ref(l).equals(id)) return l;
    return MissingNode.getInstance();
  }

  static boolean frozen(ObjectNode x, String id) {
    return x.path("actual").has(id) || !lock(brief(x), id).isMissingNode();
  }

  void discover(ObjectNode x) throws Exception {
    var b = brief(x);
    var old = x.path("previous").path("stops");
    var tags = strings(x.path("tags"));
    var excluded = strings(b.path("exclude"));
    if (b.path("note").asText().matches(".*(不要|不想|禁止).*"))
      for (String type : TYPES)
        if (b.path("note").asText().matches(".*(不要|不想|禁止)" + type + ".*")) excluded.add(type);
    boolean indoor =
        b.path("indoor").asBoolean()
            || (!b.has("indoor") && b.path("note").asText().contains("只去室内"));
    if (!x.has("checkedWeather") && research.enabled(x, "weather") && Research.remaining(x) > 10)
      research.execute(x, new Research.Action("weather", "武汉"), "POLICY");
    if (x.path("round").asInt() == 1 && research.enabled(x, "map") && Research.remaining(x) > 11) {
      research.menu(x).stream()
          .filter(
              a ->
                  a.name().equals("searchPlaces")
                      && strings(x.path("explicit")).contains(a.subject())
                      && !excluded.contains(a.subject())
                      && strings(b.path("must")).stream()
                          .noneMatch(k -> known(x, k) && place(x, k).type().equals(a.subject())))
          .findFirst()
          .ifPresent(a -> research.execute(x, a, "POLICY"));
    }
    var all = new ArrayList<>(ALL);
    x.path("dictionary").forEach(p -> all.add(JSON.convertValue(p, Place.class)));
    var choices =
        all.stream()
            .filter(
                p ->
                    p.area().equals(b.path("area").asText())
                        && (!indoor || p.indoor())
                        && !excluded.contains(p.id())
                        && !excluded.contains(p.type())
                        && !x.path("facts").path(p.id()).path("closed").asBoolean())
            .sorted(
                Comparator.comparingInt(
                        (Place p) -> tags.contains(p.type()) ? tags.indexOf(p.type()) : 100)
                    .thenComparingInt(p -> x.path("dictionary").has(p.id()) ? 0 : 1)
                    .thenComparing(Place::id))
            .toList();
    var keep = new ArrayList<String>();
    old.forEach(v -> keep.add(ref(v)));
    var must = new LinkedHashSet<>(strings(b.path("must")));
    for (var l : b.path("locks")) must.add(ref(l));
    int size = keep.isEmpty() ? Math.max(must.size(), b.path("count").asInt(2)) : keep.size();
    String target = x.path("target").asText("");
    var orders = x.putArray("orders");
    if (size > 6 || choices.isEmpty() && keep.isEmpty()) return;
    var pool = new ArrayList<List<String>>();
    pool.add(List.of());
    for (int i = 0; i < size; i++) {
      var next = new ArrayList<List<String>>();
      String prior = keep.isEmpty() ? "" : keep.get(i);
      boolean fixed =
          !prior.isEmpty() && (frozen(x, prior) || !target.isEmpty() && !target.equals(prior));
      var keys =
          x.path("actual").has(prior) ? List.of(prior) : choices.stream().map(Place::id).toList();
      for (var prefix : pool)
        for (String k : keys) {
          if (!k.equals(prior)
              && !prior.isEmpty()
              && x.path("places").has(k)
              && x.path("places")
                  .path(k)
                  .path("poiId")
                  .asText()
                  .equals(old.path(i).path("poiId").asText())) continue;
          if (prefix.contains(k)
              || fixed && !prior.equals(k)
              || !target.isBlank() && target.equals(k)
              || !prior.equals(k) && (keep.contains(k) && frozen(x, k))) continue;
          var path = new ArrayList<>(prefix);
          path.add(k);
          if (must.stream().filter(m -> !path.contains(m)).count() > size - i - 1) continue;
          next.add(path);
        }
      if (next.size() > 128) {
        next.sort(Comparator.comparingInt(a -> rank(x, a, keep)));
        next.subList(128, next.size()).clear();
      }
      pool = next;
    }
    pool.sort(Comparator.comparingInt(a -> rank(x, a, keep)));
    var unique = new HashSet<Set<String>>();
    for (var order : pool) {
      if (!order.containsAll(must) || order.isEmpty()) continue;
      if (unique.add(Set.copyOf(order))) orders.add(JSON.valueToTree(order));
      if (orders.size() >= 6) break;
    }
    var ids = new LinkedHashSet<String>();
    if (round(b)) {
      ids.add("origin");
      ids.add("returnTo");
    }
    if (x.has("currentPlace")) ids.add("current");
    orders.forEach(a -> ids.addAll(strings(a)));
    if (!research.enabled(x, "map") || Research.remaining(x) < 10) return;
    var places = x.withObject("/places");
    for (var k : ids) {
      if (places.has(k) || ownerStop(x, k) || x.path("resolved").has(k)) continue;
      if (Research.remaining(x) < 8) break;
      Place p = known(x, k) ? place(x, k) : null;
      String name =
          p != null
              ? p.name()
              : k.equals("current") ? x.path("currentPlace").asText() : ref(b.path(k));
      var prior = old.findValues("stopKey");
      boolean priorStop = prior.stream().anyMatch(id -> id.asText().equals(k));
      var hit = gateway.call(x, "AMAP", k, () -> gateway.resolve(name, priorStop ? null : p));
      x.withObject("/resolved").put(k, true);
      if (hit != null) {
        if (excluded.contains(Research.mapKey(hit.poiId()))) continue;
        if (priorStop) {
          boolean same = false;
          for (var prev : old)
            if (k.equals(ref(prev)) && hit.poiId().equals(prev.path("poiId").asText())) same = true;
          if (!same) continue;
        }
        places.set(k, JSON.valueToTree(hit));
        if (x.path("evidence").has(k) && p != null) {
          if (p.name().equals(hit.name())) {
            for (var fact : x.path("evidence").path(k))
              ((ObjectNode) fact).put("subjectId", hit.poiId());
            x.withObject("/facts")
                .set(
                    k,
                    OfficialSources.reconcile(
                        x.path("evidence").path(k), hit.poiId(), Research.day(x)));
          } else {
            x.withObject("/facts").remove(k);
            x.withObject("/evidence").remove(k);
          }
        }
      } else if (k.equals("origin") || k.equals("returnTo")) {
        var logs = x.path("tools");
        if ("AMBIGUOUS".equals(logs.path(logs.size() - 1).path("errorCode").asText())) {
          ask(x, k, "找到多个同名地点，请补充准确的地标或入口全名", List.of());
          return;
        }
      }
    }
  }

  static int rank(ObjectNode x, List<String> order, List<String> keep) {
    int score = 0;
    var types = new HashSet<String>();
    Place last = null;
    for (int i = 0; i < order.size(); i++) {
      var p = place(x, order.get(i));
      if (!keep.isEmpty() && !keep.get(i).equals(p.id())) score += 10000;
      if (brief(x).path("note").asText().contains(p.name())) score -= 600;
      if (types.add(p.type())) {
        if (strings(x.path("tags")).contains(p.type())) score -= 500;
        score -= x.path("strategy").asText().equals("多样性") ? 150 : 15;
      }
      if (strings(x.path("avoidApplied")).contains(p.type())) score += 500;
      if (x.path("dictionary").has(p.id())) score -= 100;
      if (x.path("rain").asBoolean() && p.indoor()) score -= 50;
      if (x.path("strategy").asText().equals("低费用"))
        score += x.path("facts").path(p.id()).path("ticketFen").asInt() / 100;
      if (last != null)
        score += last.distance(p) / (x.path("strategy").asText().equals("少走路") ? 10 : 100);
      last = p;
    }
    return score;
  }

  static String originFor(ObjectNode x, List<String> order, int i) {
    int prev = i - 1;
    while (prev >= 0 && x.path("actual").path(order.get(prev)).has("SKIPPED")) prev--;
    if (x.has("currentPlace")
        && (prev < 0 || x.path("actual").path(order.get(prev)).has("LEFT"))
        && (i == order.size() || !x.path("actual").has(order.get(i)))) return "current";
    return prev < 0 ? round(brief(x)) ? "origin" : "" : order.get(prev);
  }

  void route(ObjectNode x) throws Exception {
    var b = brief(x);
    var places = x.path("places");
    if (!research.enabled(x, "map") || Research.remaining(x) < 10) return;
    var modes = strings(b.path("modes"));
    if (modes.isEmpty()) modes.add("WALK");
    var matrix = x.withObject("/matrix");
    x.withArray("tools");
    var calls = new LinkedHashMap<String, Callable<Direction>>();
    var keys = new HashMap<String, String>();
    for (var order : x.path("orders")) {
      var in = input(x, strings(order));
      var result = Solver.solve(in);
      for (int i = 0; i < in.legs().size(); i++) {
        var leg = in.legs().get(i);
        String a = leg.from(), z = leg.to(), key = a + ":" + z;
        if (!places.has(a)
            || !places.has(z)
            || x.path("actual").has(z)
            || OpenMap.isOsm(x, a)
            || OpenMap.isOsm(x, z)) continue;
        var from = JSON.treeToValue(places.get(a), Branch.class);
        var to = JSON.treeToValue(places.get(z), Branch.class);
        long departure =
            Math.max(in.available(), i == 0 ? in.depart() : result.slots().get(i - 1).end());
        for (String mode : new LinkedHashSet<>(modes)) {
          boolean transit = mode.equals("TRANSIT");
          String cache = key + ":" + mode + (transit ? ":" + departure / 900 : "");
          if (x.path("routed").has(cache) || calls.containsKey(cache)) continue;
          keys.put(cache, key);
          calls.put(
              cache,
              () ->
                  gateway.call(
                      x,
                      "AMAP",
                      key,
                      () -> gateway.route(from, to, transit, in.party(), departure)));
        }
      }
    }
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks = new LinkedHashMap<String, Future<Direction>>();
      int limit =
          20
              - db.count(
                  "select count(*) from jq_tool_call where job_id=? and provider='AMAP'",
                  x.path("jobId").asText());
      for (var e : calls.entrySet()) {
        if (tasks.size() >= limit) break;
        tasks.put(e.getKey(), pool.submit(e.getValue()));
      }
      for (var e : tasks.entrySet()) {
        var d = e.getValue().get();
        x.withObject("/routed").put(e.getKey(), true);
        if (d != null) matrix.withArray(keys.get(e.getKey())).add(JSON.valueToTree(d));
      }
    }
  }

  static JsonNode bestDirection(JsonNode options, int maxWalk, long departure, String strategy) {
    if (!options.isArray()) return options;
    long min = Long.MAX_VALUE;
    JsonNode best = MissingNode.getInstance();
    for (var d : options) {
      int walk = d.path("walk").asInt();
      if ("TRANSIT".equals(d.path("mode").asText())
          && Math.abs(d.path("departure").asLong() - departure) > 900) continue;
      long score =
          d.path("seconds").asInt()
              + (walk > maxWalk ? 1000000L : 0)
              + (d.path("lastDeparture").asLong(Long.MAX_VALUE) < departure ? 2000000L : 0)
              + (strategy.equals("少走路")
                  ? walk * 4L
                  : strategy.equals("低费用") ? d.path("fare").asLong() * 10 : 0);
      if (score < min) {
        min = score;
        best = d;
      }
    }
    return best;
  }

  static Input input(ObjectNode x, List<String> order) {
    var b = brief(x);
    long depart = seconds(b, "departAt"), end = seconds(b, "latestArrival");
    long midnight = date(depart).toLocalDate().atStartOfDay(WH).toEpochSecond();
    int party = b.path("partySize").asInt(2);
    var visits = new ArrayList<Visit>();
    var legs = new ArrayList<Leg>();
    for (String k : order) {
      Place p = place(x, k);
      var l = lock(b, k);
      var a = x.path("actual").path(k);
      int duration = l.path("durationMin").asInt(p.minutes()) * 60;
      var f = x.path("facts").path(k);
      long price = f.path("ticketFen").asLong(0);
      Charge charge = new Charge(price, f.path("ticketFenDated").asBoolean() ? price : null, true);
      if (a.has("LEFT"))
        for (var previous : x.at("/previous/stops"))
          if (ref(previous).equals(k)) {
            long cost = previous.path("costFen").asLong();
            charge = new Charge(cost, cost, false);
          }
      boolean verified =
          f.path("verified").asBoolean()
              && (!f.path("reservation").asBoolean()
                  || "USER_RESERVED".equals(l.path("kind").asText()))
              && x.path("places").has(k);
      long close = midnight + f.path("close").asLong(1440) * 60;
      visits.add(
          new Visit(
              k,
              midnight + f.path("open").asLong(0) * 60,
              close,
              f.has("lastEntry") ? midnight + f.path("lastEntry").asLong() * 60 : close,
              seconds(l, "start"),
              0,
              duration,
              l.has("start") ? duration : Math.max(900, duration - 900),
              charge,
              verified,
              seconds(a, "ARRIVED"),
              seconds(a, "LEFT"),
              a.has("SKIPPED")));
    }
    long at = Math.max(depart, x.path("available").asLong());
    for (int i = 0; i <= order.size(); i++) {
      String a = originFor(x, order, i),
          z = i == order.size() ? round(b) ? "returnTo" : "" : order.get(i);
      boolean skipped = i < order.size() && visits.get(i).skipped();
      if (i < order.size() && visits.get(i).arrived() > 0) {
        JsonNode previous = MissingNode.getInstance();
        for (var old : x.at("/previous/legs"))
          if (old.path("to").asText().equals(z)) previous = old;
        if (!previous.isMissingNode()) {
          long fare = previous.path("fareFen").asLong();
          legs.add(
              new Leg(
                  previous.path("from").asText(),
                  z,
                  previous.path("mode").asText(),
                  previous.path("seconds").asInt(),
                  previous.path("walk").asInt(),
                  0,
                  Long.MAX_VALUE,
                  new Charge(fare, fare, false),
                  true));
          at = Math.max(x.path("available").asLong(), visits.get(i).left());
          continue;
        }
      }
      boolean boundary = a.isEmpty() || z.isEmpty() || skipped;
      var d =
          bestDirection(
              x.path("matrix").path(a + ":" + z),
              b.path("maxWalkMinutesPerLeg").asInt(30) * 60,
              at,
              x.path("strategy").asText());
      int duration = boundary ? 0 : d.path("seconds").asInt(0);
      boolean transit = d.path("mode").asText().equals("TRANSIT");
      boolean unknown = !boundary && d.isMissingNode();
      legs.add(
          new Leg(
              a,
              z,
              boundary ? "NONE" : d.path("mode").asText("UNKNOWN"),
              duration,
              boundary ? 0 : d.path("walk").asInt(duration),
              0,
              d.path("lastDeparture").asLong(Long.MAX_VALUE),
              new Charge(d.path("fare").asLong(), unknown ? null : d.path("fare").asLong(), false),
              boundary
                  || (!d.isMissingNode() && !transit && !d.path("walkEstimated").asBoolean())));
      if (i < visits.size() && !skipped) {
        var v = visits.get(i);
        at =
            Math.max(at + duration, i == 0 ? seconds(b, "meetNotBefore") : 0)
                + (i == 0 ? b.path("meetBufferMin").asInt() * 60 : 0);
        at = Math.max(at, Math.max(v.open(), v.fixed())) + v.preferred();
        if (v.left() > 0) at = Math.max(v.left(), x.path("available").asLong());
      }
    }
    var budget = b.path("budget");
    Map<String, Long> paid = new HashMap<>();
    x.path("paid").fields().forEachRemaining(e -> paid.put(e.getKey(), e.getValue().asLong()));
    return new Input(
        depart,
        seconds(b, "meetNotBefore"),
        b.path("meetBufferMin").asInt(0) * 60,
        end,
        party,
        budget.hasNonNull("amountFen") ? amount(budget.path("amountFen")) : null,
        budget.path("includeTransport").asBoolean(true),
        b.path("maxWalkMinutesPerLeg").asInt(30) * 60,
        visits,
        legs,
        round(b),
        paid,
        x.path("available").asLong());
  }

  void solveAll(ObjectNode x) {
    x.remove("adjustments");
    var trials = x.putArray("trials");
    for (var path : x.path("orders")) {
      var in = Routing.choose(x, input(x, strings(path)));
      var r = Solver.solve(in);
      trials.add(obj("input", in, "slots", r.slots()));
    }
  }

  static boolean estimatedWalk(ObjectNode x, Leg l) {
    for (var d : x.path("matrix").path(l.from() + ":" + l.to()))
      if (l.mode().equals(d.path("mode").asText()) && d.path("seconds").asInt() == l.seconds())
        return d.path("walkEstimated").asBoolean();
    return true;
  }

  static ObjectNode render(ObjectNode x, Input in, Result r) {
    var b = brief(x);
    var old = x.path("previous");
    boolean timed = in.legs().stream().noneMatch(l -> l.mode().equals("UNKNOWN"));
    var plan =
        obj(
            "schema",
            2,
            "planId",
            id(),
            "parentId",
            old.get("planId"),
            "scope",
            in.round() ? "ROUND_TRIP" : "ACTIVITY_ONLY",
            "validation",
            r.validation(),
            "costFen",
            obj("lower", r.lower(), "upper", r.upper(), "kind", "ESTIMATE"),
            "includeTransport",
            in.transport(),
            "walkMinutes",
            Math.ceilDiv(r.walk(), 60),
            "departAt",
            date(in.depart()),
            "finishAt",
            timed ? date(r.finish()) : null,
            "homeAt",
            in.round() && r.validation().equals("PASS") ? date(r.finish()) : null,
            "latestLeave",
            timed ? date(r.slots().getLast().latestLeave()) : null,
            "slackMinutes",
            timed ? Math.floorDiv(in.deadline() - r.finish(), 60) : null,
            "unknowns",
            r.unknowns(),
            "problems",
            r.problems(),
            "weather",
            x.path("weather").asText("天气未核实"),
            "links",
            x.get("links"),
            "tools",
            x.get("tools"),
            "rain",
            x.path("rain").asBoolean(),
            "trace",
            x.get("trace"),
            "avoidApplied",
            x.get("avoidApplied"),
            "memoryMatches",
            x.get("memoryMatches"),
            "memoryDefaults",
            x.get("memoryDefaults"),
            "policyVersion",
            4,
            "observedAt",
            now(),
            "validUntil",
            now().plusMinutes(30));
    var stops = plan.putArray("stops");
    var legs = plan.putArray("legs");
    var diff = plan.putArray("diff");
    for (var tool : x.path("tools"))
      if (tool.path("status").asText().equals("OK")
          && time(tool.path("validUntil").asText())
              .isBefore(time(plan.path("validUntil").asText())))
        plan.set("validUntil", tool.get("validUntil"));
    var seen = new HashSet<String>();
    int score = 0;
    var types = new HashSet<String>();
    for (int i = 0; i < in.visits().size(); i++) {
      var v = in.visits().get(i);
      var p = place(x, v.key());
      var s = r.slots().get(i);
      var branch = x.path("places").path(v.key());
      var lock = lock(b, v.key());
      String name = branch.path("name").asText("");
      String poi = branch.path("poiId").asText("");
      if (!seen.add(poi)) return null;
      if (!branch.isMissingNode()) score += 40;
      if (strings(x.path("avoidApplied")).contains(p.type())) score -= 160;
      if (x.path("dictionary").has(v.key())) score += 35;
      if (b.path("note").asText().contains(p.name())) score += 250;
      if (v.verified()) score += 50;
      for (var m : x.path("memoryMatches"))
        if (v.key().equals(m.path("placeRef").asText())) score += m.path("weight").asInt() / 2;
      for (var fact : x.path("evidence").path(v.key()))
        if (time(fact.path("expiresAt").asText()).isBefore(time(plan.path("validUntil").asText())))
          plan.set("validUntil", fact.get("expiresAt"));
      var stop =
          obj(
              "stopKey",
              v.key(),
              "placeRef",
              v.key(),
              "name",
              name,
              "type",
              p.type(),
              "indoor",
              p.indoor(),
              "poiId",
              poi,
              "address",
              branch.path("address").asText(""),
              "lng",
              branch.at("/point/lng"),
              "lat",
              branch.at("/point/lat"),
              "mapDataAt",
              OpenMap.osm(poi)
                  ? x.path("previousMapTimes").has(v.key())
                      ? x.path("previousMapTimes").get(v.key())
                      : x.get("mapDataAt")
                  : null,
              "coordinateSystem",
              OpenMap.osm(poi) ? "WGS84" : "GCJ-02",
              "estimated",
              branch.isMissingNode(),
              "start",
              date(s.start()),
              "end",
              date(s.end()),
              "latestLeave",
              timed ? date(s.latestLeave()) : null,
              "costFen",
              in.paid().getOrDefault(v.key(), v.skipped() ? 0L : v.cost().lower(in.party())),
              "skipped",
              v.skipped(),
              "completed",
              v.left() > 0,
              "facts",
              x.path("facts").get(v.key()),
              "evidence",
              x.path("evidence").get(v.key()),
              "definition",
              x.path("dictionary").get(v.key()),
              "lock",
              lock.path("kind").asText("NONE"),
              "source",
              OpenMap.osm(poi)
                  ? "© OpenStreetMap contributors · 门店信息待核实"
                  : v.verified()
                      ? "高德地点 · 官网日期公告"
                      : branch.isMissingNode() ? "缺少位置" : "高德 POI · 营业与价格待核实");
      for (var prev : old.path("stops"))
        if (prev.path("stopKey").asText().equals(v.key())
            && prev.path("ownerLocation").asBoolean()) {
          poi = prev.path("poiId").asText();
          stop.remove(List.of("lat", "lng", "evidence", "facts"));
          stop.put("poiId", poi)
              .put("name", prev.path("name").asText())
              .put("address", prev.path("address").asText())
              .put("source", "本人指定地点")
              .put("ownerLocation", true);
        }
      if (!v.skipped()
          && v.left() == 0
          && !in.paid().containsKey(v.key())
          && !x.path("facts").path(v.key()).has("ticketFen")) stop.putNull("costFen");
      stops.add(stop);
      types.add(p.type());
      if (x.path("rain").asBoolean() && p.indoor()) score += 4;
      if (!old.isMissingNode()) {
        var prev = old.path("stops").path(i);
        if ((frozen(x, p.id())
                || !x.path("target").asText().isBlank()
                    && !x.path("target").asText().equals(prev.path("stopKey").asText()))
            && !prev.path("poiId").asText().equals(poi)) return null;
        if (!v.key().equals(ref(prev)) && prev.path("poiId").asText().equals(poi)) return null;
        if (!v.key().equals(ref(prev))) score -= 10000;
        if (!prev.path("start").asText().equals(stop.path("start").asText())
            || !v.key().equals(ref(prev)))
          diff.add(
              prev.path("name").asText()
                  + " "
                  + prev.path("start").asText()
                  + " → "
                  + name
                  + " "
                  + date(s.start()));
      }
    }
    if (!timed) plan.putNull("walkMinutes");
    var matched = plan.putArray("matched");
    var missed = plan.putArray("unmatched");
    for (String tag : strings(x.path("tags")))
      if (types.contains(tag)) {
        if (strings(x.path("explicit")).contains(tag)) score += 200;
        else
          for (var match : x.path("memoryMatches"))
            if (tag.equals(match.path("type").asText())) score += match.path("weight").asInt();
        matched.add(tag);
      } else missed.add(tag);
    for (var l : in.legs())
      if (!l.mode().equals("NONE"))
        legs.add(
            obj(
                "from",
                l.from(),
                "to",
                l.to(),
                "mode",
                l.mode(),
                "seconds",
                l.mode().equals("UNKNOWN") ? null : l.seconds(),
                "walk",
                l.mode().equals("UNKNOWN") ? null : l.walk(),
                "fareFen",
                in.paid().containsKey("leg:" + l.from() + ":" + l.to())
                    ? in.paid().get("leg:" + l.from() + ":" + l.to())
                    : l.fare().high(),
                "past",
                x.path("actual").has(l.to()),
                "distanceMeters",
                x.path("walkMeters").get(l.from() + ":" + l.to()),
                "walkEstimated",
                !l.verified() && !l.mode().equals("UNKNOWN") && estimatedWalk(x, l),
                "lastDeparture",
                l.lastDeparture() == Long.MAX_VALUE ? null : date(l.lastDeparture()),
                "verified",
                l.verified(),
                "source",
                x.path("actual").has(l.to())
                    ? "原行程记录"
                    : l.verified()
                        ? "高德步行 · 路线预计用时"
                        : l.mode().equals("TRANSIT") ? "高德公交 · 须核实班次与步行" : "缺少路线"));
    if (old.has("planId"))
      diff.add("预计金额变化 " + (r.lower() - old.at("/costFen/lower").asLong()) + " 分，采纳后重设提醒");
    plan.put(
        "score",
        score
            + in.visits().size() * 100
            - r.walk() / ("少走路".equals(x.path("strategy").asText()) ? 10 : 60)
            - (int)
                Math.min(1000, r.lower() / ("低费用".equals(x.path("strategy").asText()) ? 50 : 500))
            + ("多样性".equals(x.path("strategy").asText()) ? types.size() * 30 : 0));
    return plan;
  }

  void validateAll(ObjectNode x) throws Exception {
    var candidates = new ArrayList<ObjectNode>();
    var issues = x.putArray("issues");
    x.path("facts")
        .fields()
        .forEachRemaining(
            e -> {
              if (e.getValue().path("closed").asBoolean())
                issues.add(place(x, e.getKey()).name() + " 有闭馆信息，未确认恢复开放，已排除");
            });
    boolean incomplete = !issues.isEmpty();
    for (var trial : x.path("trials")) {
      Input in = JSON.treeToValue(trial.get("input"), Input.class);
      var slots = Arrays.asList(JSON.treeToValue(trial.get("slots"), Slot[].class));
      var r = Solver.validate(in, slots);
      if (r.validation().equals("FAIL")) {
        r.problems().forEach(issues::add);
        incomplete |=
            in.legs().stream().anyMatch(l -> !l.verified())
                || r.problems().stream().anyMatch(m -> m.startsWith("最低费用"));
        continue;
      }
      String missing = LivePlanning.checkRoute(x, in);
      if (!missing.isEmpty()) {
        if (issues.size() < 6) issues.add(missing);
        incomplete = true;
        continue;
      }
      var plan = render(x, in, r);
      if (plan != null) candidates.add(plan);
      else incomplete = true;
    }
    candidates.sort(
        Comparator.comparingInt(
                (ObjectNode p) ->
                    (LivePlanning.covered(x, p) ? 1000000 : 0)
                        + p.path("score").asInt()
                        + (p.path("validation").asText().equals("PASS") ? 100000 : 0))
            .reversed());
    if (candidates.size() > 3) candidates.subList(3, candidates.size()).clear();
    if (!candidates.isEmpty()) issues.removeAll();
    if (candidates.isEmpty() && !issues.isEmpty()) {
      var options = x.putArray("adjustments");
      for (var trial : x.path("trials")) {
        Input in = JSON.treeToValue(trial.get("input"), Input.class);
        if (in.legs().stream().anyMatch(l -> l.mode().equals("UNKNOWN"))) continue;
        var result = Solver.solve(in);
        long missing = Math.max(0, result.finish() - in.deadline());
        if (missing <= 0
            || !date(result.finish()).toLocalDate().equals(date(in.depart()).toLocalDate()))
          continue;
        Input alternative =
            new Input(
                in.depart(),
                in.meet(),
                in.buffer(),
                result.finish(),
                in.party(),
                in.budget(),
                in.transport(),
                in.walkLimit(),
                in.visits(),
                in.legs(),
                in.round(),
                in.paid(),
                in.available());
        if (Solver.solve(alternative).problems().isEmpty()) {
          options.add(
              obj(
                  "field",
                  "latestArrival",
                  "value",
                  date(result.finish()),
                  "validation",
                  Solver.solve(alternative).validation()));
          issues.add("按当前估算，结束上限延至 " + date(result.finish()).toLocalTime() + " 可消除时间冲突，仍需核实。");
          break;
        }
      }
    }
    x.set("candidates", JSON.valueToTree(candidates));
    if (candidates.isEmpty() && issues.isEmpty()) issues.add("找不到符合锁定、排除和片区条件的组合，请核对站点或解锁。");
    boolean limit = false;
    for (var c : x.path("tools"))
      if ("QUOTA_EXCEEDED".equals(c.path("status").asText())) limit = true;
    x.put(
        "outcome",
        limit && candidates.isEmpty()
            ? "LIMIT_REACHED"
            : candidates.isEmpty() && !incomplete && x.path("orders").size() > 0
                ? "INFEASIBLE"
                : !candidates.isEmpty()
                        && candidates.getFirst().path("validation").asText().equals("PASS")
                    ? "CANDIDATES"
                    : "NEEDS_VERIFICATION");
  }
}
