package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.node.*;
import java.util.*;

final class LivePlanning {
  static void fail(ObjectNode x, String code, String reason) {
    x.put("failure", reason).put("outcome", code).put("next", "END");
    x.putArray("candidates");
    x.putArray("issues").add(reason);
    x.remove("adjustments");
  }

  static boolean ready(ObjectNode x, Tools tools) {
    var names = new LinkedHashMap<String, String>();
    names.put("model", "DeepSeek");
    names.put("map", "高德");
    names.put("web", "Brave");
    if (x.at("/permissions/weather").asBoolean()) names.put("weather", "天气");
    var flags = tools.agentCapabilities();
    var missing = new ArrayList<String>();
    var consent = new ArrayList<String>();
    names.forEach(
        (k, name) -> {
          if (!flags.get(k)) missing.add(name);
          else if (!x.path("permissions").path(k).asBoolean()) consent.add(name);
        });
    if (!missing.isEmpty()) fail(x, "NOT_CONFIGURED", "未配置服务：" + String.join("、", missing));
    else if (!consent.isEmpty())
      fail(x, "PERMISSION_REQUIRED", "本次未授权：" + String.join("、", consent));
    return !x.has("failure");
  }

  static String checkRoute(ObjectNode x, Solver.Input in) {
    for (var v : in.visits()) {
      if (v.skipped() || v.left() > 0) continue;
      var p = x.path("places").path(v.key());
      if (p.path("poiId").asText().isBlank()
          || p.path("name").asText().isBlank()
          || OpenMap.isOsm(x, v.key())
          || !p.at("/point/lng").isNumber()
          || !p.at("/point/lat").isNumber()) return "未取得高德分店或入口坐标";
      if (x.path("facts").path(v.key()).path("closed").asBoolean()) return "站点已关闭";
    }
    for (var leg : in.legs()) {
      if ("NONE".equals(leg.mode()) || x.path("actual").has(leg.to())) continue;
      if ("UNKNOWN".equals(leg.mode()) || estimatedWalk(x, leg)) return "未取得高德路线或准确步行时长";
      if (leg.walk() > in.walkLimit()) return "超过单段步行上限";
    }
    return "";
  }

  static boolean covered(ObjectNode x, com.fasterxml.jackson.databind.JsonNode plan) {
    if (plan.path("stops").isEmpty()) return false;
    for (var stop : plan.path("stops")) {
      String k = ref(stop);
      if (x.path("actual").has(k)) continue;
      String id = stop.path("poiId").asText("");
      if (id.isBlank() || !id.equals(x.path("searchSubjects").path(k).asText(""))) return false;
    }
    return true;
  }

  static void finish(ObjectNode x) {
    boolean model = false, map = false;
    for (var action : x.path("trace"))
      if ("MODEL".equals(action.path("actor").asText())) model = true;
    for (var call : x.path("tools"))
      if ("OK".equals(call.path("status").asText())
          && "AMAP".equals(call.path("provider").asText())) map = true;
    if (!model) fail(x, "MODEL_UNAVAILABLE", "没有有效的 DeepSeek 工具决策");
    else if (!map) fail(x, "MAP_UNAVAILABLE", "高德未返回可用地点或路线");
    else if (x.at("/permissions/weather").asBoolean() && !x.hasNonNull("weather"))
      fail(x, "WEATHER_UNAVAILABLE", "本次天气查询未完成");
    else if (!x.path("candidates").isEmpty()) {
      var kept = JSON.createArrayNode();
      for (var plan : x.path("candidates")) {
        if (covered(x, plan)) kept.add(plan);
      }
      if (kept.isEmpty()) fail(x, "SEARCH_INCOMPLETE", "Brave 未返回各站对应的网页或门店资料，无法完成核查");
      else {
        x.set("candidates", kept);
        x.put(
            "outcome",
            "PASS".equals(kept.at("/0/validation").asText()) ? "CANDIDATES" : "NEEDS_VERIFICATION");
      }
    } else if ("NEEDS_VERIFICATION".equals(x.path("outcome").asText())) {
      fail(x, "EVIDENCE_INCOMPLETE", x.at("/issues/0").asText("缺少可核实的地点或路线"));
    }
  }
}
