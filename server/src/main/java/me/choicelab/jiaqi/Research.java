package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.OfficialSources.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.time.*;
import java.util.*;

// This is both the model's action space and the dispatch allowlist.
final class Research {
  record Action(String name, String subject) {
    String key() {
      return name + "_" + subject;
    }
  }

  static final Map<String, String> DESCRIPTION =
      Map.of(
          "webSearch", "检索指定场馆的公开营业与公告信息",
          "verifyFact", "核对场馆原文，查证时间、价格及冲突",
          "searchPlaces", "按活动类别寻找附近真实分店",
          "weather", "核实出行时段降水",
          "optimize", "调整候选排序并重新求解");
  final Gateway gateway;

  Research(Gateway gateway) {
    this.gateway = gateway;
  }

  static List<ObjectNode> schema(List<Action> menu) {
    var tools = new ArrayList<ObjectNode>();
    for (var name : menu.stream().map(Action::name).distinct().toList()) {
      var values = menu.stream().filter(a -> name.equals(a.name())).map(Action::subject).toList();
      tools.add(
          obj(
              "type",
              "function",
              "function",
              obj(
                  "name",
                  name,
                  "description",
                  DESCRIPTION.get(name),
                  "parameters",
                  obj(
                      "type",
                      "object",
                      "additionalProperties",
                      false,
                      "required",
                      List.of("subject"),
                      "properties",
                      obj("subject", obj("type", "string", "enum", values))))));
    }
    return tools;
  }

  static Action decode(JsonNode response, List<Action> menu) throws IOException {
    var calls = response.at("/choices/0/message/tool_calls");
    if (!calls.isArray()
        || calls.size() != 1
        || !"function".equals(calls.path(0).path("type").asText()))
      throw new IOException("INVALID_ACTION");
    var f = calls.at("/0/function");
    String input = f.path("arguments").asText("");
    if (input.length() > 180) throw new IOException("INVALID_ACTION");
    try {
      var args =
          JSON.reader()
              .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
              .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
              .readTree(input);
      var result = new Action(f.path("name").asText(), args.path("subject").asText());
      if (args.isObject()
          && args.size() == 1
          && args.path("subject").isTextual()
          && menu.contains(result)) return result;
    } catch (Exception ignored) {
    }
    throw new IOException("INVALID_ACTION");
  }

  boolean enabled(ObjectNode x, String flag) {
    return x.path("permissions").path(flag).asBoolean()
        && Boolean.TRUE.equals(gateway.tools.agentCapabilities().get(flag));
  }

  static LocalDate day(ObjectNode x) {
    return date(seconds(brief(x), "departAt")).toLocalDate();
  }

  static String subject(ObjectNode x, String k) {
    return x.path("places").path(k).path("poiId").asText(k);
  }

  static String name(ObjectNode x, String k) {
    return x.path("places").path(k).path("name").asText(place(x, k).name());
  }

  static String pending(ObjectNode x, String k) {
    for (var l : x.path("sources").path(k))
      if (!x.path("read").has(hash(l.path("url").asText()))) return l.path("url").asText();
    return "";
  }

  static boolean needed(ObjectNode x, String k) {
    var facts = x.path("facts").path(k);
    return !facts.path("verified").asBoolean() && !pending(x, k).isBlank();
  }

  List<Action> menu(ObjectNode x) {
    var options = new LinkedHashSet<Action>();
    var b = brief(x);
    var wanted = new LinkedHashSet<>(strings(b.path("must")));
    for (var l : b.path("locks")) wanted.add(ref(l));
    for (var p : ALL)
      if (p.area().equals(b.path("area").asText()) && b.path("note").asText().contains(p.name()))
        wanted.add(p.id());
    for (var s : x.at("/previous/stops")) wanted.add(ref(s));
    for (var c : x.path("candidates")) for (var s : c.path("stops")) wanted.add(ref(s));
    for (var a : x.path("orders")) wanted.addAll(strings(a));
    if (enabled(x, "web")) {
      for (String k : wanted) {
        if (!known(x, k) || !x.path("places").has(k) || x.path("actual").has(k) || ownerStop(x, k))
          continue;
        if (needed(x, k) && x.path("read").size() < 5) options.add(new Action("verifyFact", k));
        else if (!x.path("searched").has(k)
            && x.path("searched").size() < 6
            && (ROOTS.containsKey(name(x, k))
                || gateway.tools.searchEnabled()
                    && (place(x, k).type().equals("看展")
                        || b.path("note").asText().matches(".*(营业|展览|预约|闭馆|门票).*"))))
          options.add(new Action("webSearch", k));
      }
    }
    if (enabled(x, "weather") && !x.has("checkedWeather")) options.add(new Action("weather", "武汉"));
    if (enabled(x, "map")) {
      var types = new LinkedHashSet<>(strings(x.path("tags")));
      if (types.isEmpty() || x.path("round").asInt() > 1) types.addAll(List.of("咖啡", "美食", "看展"));
      types.stream()
          .filter(TYPES::contains)
          .filter(t -> !strings(x.path("avoidApplied")).contains(t))
          .filter(t -> !strings(b.path("exclude")).contains(t))
          .limit(4)
          .forEach(t -> options.add(new Action("searchPlaces", t)));
    }
    if (!x.path("issues").isEmpty() || x.path("round").asInt() == 1 && enabled(x, "model")) {
      options.add(new Action("optimize", "少走路"));
      options.add(new Action("optimize", "低费用"));
      options.add(new Action("optimize", "多样性"));
    }
    var pending =
        options.stream()
            .filter(a -> a.name.equals("verifyFact") || !x.path("done").has(a.key()))
            .toList();
    var urgent =
        pending.stream()
            .filter(
                a ->
                    a.name.equals("verifyFact")
                        && !x.path("facts").path(a.subject).path("conflicts").isEmpty()
                        && !x.path("facts").path(a.subject).path("closed").asBoolean())
            .toList();
    return urgent.isEmpty() ? pending : urgent;
  }

  void decide(ObjectNode x) {
    int round = x.path("round").asInt() + 1;
    x.put("round", round);
    var menu = menu(x);
    var agenda = x.putArray("agenda");
    menu.forEach(a -> agenda.add(a.key()));
    if (menu.isEmpty()) return;
    Action chosen = null;
    if (enabled(x, "model")
        && remaining(x) > 18
        && x.path("modelCalls").asInt() < 3
        && !x.has("failure")) {
      var goals = new TreeMap<String, String>();
      for (var a : menu)
        if (a.name.equals("webSearch") || a.name.equals("verifyFact"))
          goals.put(a.subject, place(x, a.subject).type());
      var data =
          obj(
              "round",
              round,
              "interests",
              strings(x.path("tags")).stream().filter(TYPES::contains).toList(),
              "must",
              strings(brief(x).path("must")).stream().filter(goals::containsKey).toList(),
              "places",
              goals,
              "indoor",
              brief(x).path("indoor").asBoolean(),
              "rain",
              x.path("rain").asBoolean(),
              "observations",
              x.get("trace"),
              "candidates",
              x.path("candidates").size(),
              "conflicts",
              x.path("issues").size());
      data.put(
          "windowMinutes",
          (seconds(brief(x), "latestArrival") - seconds(brief(x), "departAt")) / 60);
      data.put("stops", brief(x).path("count").asInt(2));
      data.put("budgetLimited", brief(x).at("/budget/amountFen").isIntegralNumber());
      data.put("strategy", x.path("strategy").asText(""));
      for (int retry = 0;
          retry < 2 && chosen == null && x.path("modelCalls").asInt() < 3 && remaining(x) > 18;
          retry++) {
        x.put("modelCalls", x.path("modelCalls").asInt() + 1);
        chosen =
            gateway.call(
                x,
                "MODEL",
                "select",
                () -> {
                  var response = gateway.tools.decide(schema(menu), data);
                  x.put(
                      "tokens",
                      x.path("tokens").asLong()
                          + Math.max(0, response.at("/usage/total_tokens").asLong()));
                  return decode(response, menu);
                });
        if (chosen == null) {
          var logs = x.path("tools");
          if (!"INVALID_ACTION".equals(logs.path(logs.size() - 1).path("errorCode").asText()))
            break;
          data.put("repair", "只选一个工具，subject 必须来自枚举");
        }
      }
    }
    if (chosen == null) {
      LivePlanning.fail(x, "MODEL_UNAVAILABLE", "DeepSeek 未返回有效的工具调用，未生成方案");
      return;
    }
    x.put("actor", "MODEL");
    x.set("action", JSON.valueToTree(chosen));
  }

  static long remaining(ObjectNode x) {
    return x.has("deadline")
        ? Duration.between(now(), time(x.path("deadline").asText())).getSeconds()
        : 45;
  }

  void act(ObjectNode x) {
    var a = x.remove("action");
    if (a == null) return;
    var action = JSON.convertValue(a, Action.class);
    if (!menu(x).contains(action)) throw new IllegalStateException("stale action");
    execute(x, action, x.path("actor").asText());
  }

  void checkShortlist(ObjectNode x) {
    for (var order : x.path("orders")) {
      var in = Routing.choose(x, input(x, strings(order)));
      if (!LivePlanning.checkRoute(x, in).isEmpty() || !Solver.solve(in).problems().isEmpty())
        continue;
      for (var key : strings(order)) {
        if (x.path("actual").has(key) || x.path("searched").has(key)) continue;
        if (x.path("searched").size() >= 6 || remaining(x) < 10) return;
        execute(x, new Action("webSearch", key), "POLICY");
      }
      // Recompute visits with verified hours before checking a different combination.
      var checked = Routing.choose(x, input(x, strings(order)));
      if (LivePlanning.checkRoute(x, checked).isEmpty()
          && Solver.solve(checked).problems().isEmpty()
          && strings(order).stream()
              .allMatch(k -> x.path("actual").has(k) || x.path("searchSubjects").has(k))) return;
    }
  }

  void execute(ObjectNode x, Action action, String actor) {
    String k = action.subject;
    String status;
    int start = x.path("tools").size();
    switch (action.name) {
      case "weather" -> {
        var b = brief(x);
        x.put("checkedWeather", true);
        var result =
            gateway.call(
                x,
                "WEATHER",
                "武汉",
                () ->
                    gateway.tools.forecast(
                        new Planner.Brief(
                            b.path("area").asText(),
                            day(x),
                            date(seconds(b, "departAt")).toLocalTime().toSecondOfDay() / 60,
                            date(seconds(b, "latestArrival")).toLocalTime().toSecondOfDay() / 60,
                            0,
                            "",
                            "",
                            "",
                            "",
                            false,
                            false,
                            true,
                            false,
                            false)));
        if (result != null) x.put("weather", result.report()).put("rain", result.indoor());
        status = result == null ? "UNKNOWN" : result.indoor() ? "RAIN" : "NO_RAIN_SIGNAL";
      }
      case "webSearch" -> {
        String name = name(x, k);
        x.withObject("/searched").put(k, true);
        if (!ROOTS.containsKey(name)) MerchantHours.amap(x, k);
        int resultCount = 0;
        if (gateway.tools.searchEnabled()) {
          var links =
              gateway.call(
                  x,
                  gateway.tools.searchProvider(),
                  k,
                  () -> gateway.tools.search(name, place(x, k).type(), day(x), x, k));
          if (links == null) resultCount = -1;
          else {
            resultCount = links.size();
            var logs = x.path("tools");
            ((ObjectNode) logs.path(logs.size() - 1))
                .put("resultCount", links.size())
                .put("placeName", name);
            for (var link : links) source(x, k, name, link);
            if (!links.isEmpty()) x.withObject("/searchSubjects").put(k, subject(x, k));
            if (x.path("localIds").has(k)) {
              var details =
                  gateway.call(
                      x,
                      "BRAVE_LOCAL",
                      k,
                      () -> gateway.tools.localDetails(x.path("localIds").path(k)));
              if (details != null) MerchantHours.attach(x, k, details);
              x.withObject("/localIds").remove(k);
            }
          }
        }
        if (ROOTS.containsKey(name)) {
          var url = ROOTS.get(name);
          if (name.equals("江汉关博物馆")) url += "site-home.html";
          if (name.equals("湖北省博物馆")) url = "https://hbww.org.cn/fuwu/index.html";
          source(x, k, name, new Tools.Link(name + "官网", url));
          status = read(x, k, url);
        } else if (!merchantUrl(gateway.tools, subject(x, k)).isEmpty()) {
          var url = merchantUrl(gateway.tools, subject(x, k));
          source(x, k, name, new Tools.Link(name + "门店官网", url));
          status = read(x, k, url);
        } else if (resultCount < 0) status = "UNAVAILABLE";
        else
          status =
              resultCount == 0
                  ? "NO_RELEVANT_RESULTS"
                  : x.at("/sources/" + k).isEmpty() ? "LEADS_ONLY" : "FOUND";
      }
      case "verifyFact" -> status = read(x, k, pending(x, k));
      case "searchPlaces" -> status = searchPlaces(x, k);
      case "optimize" -> {
        x.put("strategy", k);
        status = "APPLIED";
      }
      default -> throw new IllegalArgumentException();
    }
    for (int i = start; i < x.path("tools").size(); i++)
      ((ObjectNode) x.path("tools").path(i))
          .put("action", action.name)
          .put("round", x.path("round").asInt());
    x.withObject("/done").put(action.key(), true);
    x.withArray("trace")
        .add(
            obj(
                "round",
                x.path("round").asInt(),
                "actor",
                actor,
                "tool",
                action.name,
                "subject",
                k,
                "observation",
                status));
  }

  static void source(ObjectNode x, String k, String name, Tools.Link l) {
    var link = JSON.valueToTree(l);
    var links = x.withArray("links");
    for (var old : links) if (old.path("url").asText().equals(l.url())) return;
    links.add(link);
    if (allowed(name, l.url())) x.withObject("/sources").withArray(k).add(link);
  }

  String read(ObjectNode x, String k, String url) {
    x.withObject("/read").put(hash(url), true);
    String name = name(x, k), subject = subject(x, k);
    var page =
        gateway.call(
            x,
            "OFFICIAL",
            k,
            () ->
                !url.isEmpty() && url.equals(merchantUrl(gateway.tools, subject))
                    ? OfficialSources.merchant(gateway.tools, x.path("places").path(k), day(x))
                    : OfficialSources.read(gateway.tools, name, subject, url, day(x)));
    if (page == null) return "UNAVAILABLE";
    if (page.links().isEmpty() && page.facts().isEmpty()) return "NO_RELEVANT_FACTS";
    for (var l : page.links()) source(x, k, name, l);
    var list = x.withObject("/evidence").withArray(k);
    page.facts().forEach(list::add);
    var facts = reconcile(list, subject, day(x));
    x.withObject("/facts").set(k, facts);
    var calls = x.path("tools");
    ((ObjectNode) calls.path(calls.size() - 1))
        .set(
            "evidenceIds",
            JSON.valueToTree(page.facts().stream().map(f -> f.path("id").asText()).toList()));
    return facts.path("closed").asBoolean()
        ? "CLOSURE"
        : !facts.path("conflicts").isEmpty()
            ? "CONFLICT"
            : facts.path("verified").asBoolean() ? "VERIFIED" : "PARTIAL";
  }

  static String mapKey(String poiId) {
    return "m" + hash((OpenMap.osm(poiId) ? "" : "AMAP:") + poiId).substring(0, 16);
  }

  String searchPlaces(ObjectNode x, String category) {
    String area = brief(x).path("area").asText();
    var center =
        ALL.stream()
            .filter(p -> p.area().equals(area) && p.type().equals(category))
            .findFirst()
            .orElseGet(
                () -> ALL.stream().filter(p -> p.area().equals(area)).findFirst().orElseThrow());
    var template = ALL.stream().filter(p -> p.type().equals(category)).findFirst().orElseThrow();
    Place focus =
        strings(brief(x).path("must")).stream()
            .filter(k -> known(x, k))
            .map(k -> place(x, k))
            .filter(p -> p.area().equals(area))
            .findFirst()
            .orElse(center);
    if (x.has("target") && known(x, x.path("target").asText()))
      focus = place(x, x.path("target").asText());
    else if (x.at("/places/current/point").isObject()) {
      var pt = x.at("/places/current/point");
      focus =
          new Place(
              "current",
              area,
              "",
              category,
              false,
              0,
              0,
              0,
              24,
              pt.path("lng").asDouble(),
              pt.path("lat").asDouble(),
              "");
    }
    var anchor = focus;
    var result = gateway.call(x, "AMAP", category, () -> gateway.nearby(anchor, category, 1200));
    if (result == null) return "UNAVAILABLE";
    int added = 0;
    for (var hit : result) {
      var point = hit.point();
      String key = mapKey(hit.poiId());
      if (strings(brief(x).path("exclude")).contains(key)) continue;
      boolean duplicate = false;
      for (var v : x.path("places"))
        if (v.path("poiId").asText().equals(hit.poiId())
            || v.path("name").asText().equals(hit.name())
                && v.path("address").asText().equals(hit.address())
                && Math.hypot(
                        v.at("/point/lng").asDouble() - point.lng(),
                        v.at("/point/lat").asDouble() - point.lat())
                    < 0.00035) duplicate = true;
      if (duplicate) continue;
      x.withObject("/dictionary")
          .set(
              key,
              JSON.valueToTree(
                  new Place(
                      key,
                      area,
                      hit.name(),
                      category,
                      template.indoor(),
                      0,
                      template.minutes(),
                      0,
                      24,
                      point.lng(),
                      point.lat(),
                      OpenMap.osm(hit.poiId()) ? "OpenStreetMap" : "高德周边")));
      x.withObject("/places").set(key, JSON.valueToTree(hit));
      if (++added == 4) break;
    }
    return "ADDED_" + added;
  }
}
