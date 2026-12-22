package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.net.URI;
import java.text.Normalizer;
import java.time.*;
import java.util.*;

// The temporary Brave IDs are used during this call only. Never fetch a result URL.
final class MerchantHours {
  static String clean(String s) {
    return Normalizer.normalize(s, Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]+", "");
  }

  static ArrayNode ids(JsonNode results, String name) {
    var out = JSON.createArrayNode();
    for (var r : results) {
      String id = r.path("id").asText("");
      if (id.matches("[A-Za-z0-9_-]{1,160}") && clean(r.path("title").asText()).equals(clean(name)))
        out.add(id);
      if (out.size() == 4) break;
    }
    return out;
  }

  static boolean matches(JsonNode p, JsonNode hit) {
    String address = clean(p.path("address").asText(""));
    var postal = hit.path("postal_address");
    String city = clean(postal.path("addressLocality").asText(""));
    String street = clean(postal.path("streetAddress").asText(""));
    String tz = hit.path("timezone").asText("Asia/Shanghai");
    try {
      URI uri = URI.create(hit.path("url").asText(""));
      if (!"https".equals(uri.getScheme())
          || uri.getHost() == null
          || uri.getUserInfo() != null
          || uri.getPort() != -1
          || !uri.getHost().matches("[A-Za-z0-9.-]+[.][A-Za-z]{2,}")
          || uri.toString().length() > 1000) return false;
    } catch (IllegalArgumentException bad) {
      return false;
    }
    return tz.equals("Asia/Shanghai")
        && Set.of("武汉", "武汉市", "Wuhan").contains(city)
        && address.length() >= 5
        && address.equals(street)
        && address.matches(".*[0-9].*")
        && !p.path("name").asText().isBlank()
        && clean(p.path("name").asText()).equals(clean(hit.path("title").asText()));
  }

  static int minute(JsonNode time) {
    String s = time.asText();
    if (time.isObject() && time.path("hour").isInt() && time.path("minute").isInt())
      s =
          String.format(
              Locale.ROOT, "%02d:%02d", time.path("hour").asInt(), time.path("minute").asInt());
    if (!s.matches("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]")) return -1;
    return OfficialSources.minutes(s);
  }

  static void amap(ObjectNode ctx, String key) {
    var place = ctx.path("places").path(key);
    String id = place.path("poiId").asText("");
    if (!id.matches("[A-Za-z0-9_-]{3,40}")) return;
    var day = Research.day(ctx);
    boolean dated = day.equals(now().toLocalDate()) && !place.path("today").asText("").isBlank();
    String raw = clean(place.path(dated ? "today" : "weekly").asText(""));
    var match =
        java.util.regex.Pattern.compile(
                "(?:(?:周一至周日|周一到周日|每天|每日):?)?([0-2]?\\d:[0-5]\\d)[-至~]([0-2]?\\d:[0-5]\\d)")
            .matcher(raw);
    if (!match.matches()) return;
    int start = OfficialSources.minutes(match.group(1)),
        end = OfficialSources.minutes(match.group(2));
    if (start >= end || end > 1440) return;
    var facts = new ArrayList<ObjectNode>();
    String link = "https://www.amap.com/place/" + id;
    OfficialSources.add(facts, id, day, link, "open", start, dated);
    OfficialSources.add(facts, id, day, link, "close", end, dated);
    var evidence = ctx.withObject("/evidence").withArray(key);
    for (var f : facts) evidence.add(f.put("sourceType", "AMAP"));
    ctx.withObject("/facts").set(key, OfficialSources.reconcile(evidence, id, day));
  }

  static void attach(ObjectNode ctx, String key, JsonNode data) {
    var place = ctx.path("places").path(key);
    var day = Research.day(ctx);
    var candidates = new ArrayList<JsonNode>();
    for (var hit : data.path("results"))
      if (matches(place, hit)
          && (hit.path("id").isNull()
              || !hit.has("id")
              || TripAgent.strings(ctx.path("localIds").path(key))
                  .contains(hit.path("id").asText()))) candidates.add(hit);
    if (candidates.size() != 1) return;
    var hit = candidates.getFirst();
    var hours = hit.path("opening_hours");
    JsonNode periods = day.equals(now().toLocalDate()) ? hours.path("current_day") : null;
    // Never infer whether the upstream week starts on Sunday or Monday.
    if (periods == null || !periods.isArray()) {
      for (var group : hours.path("days")) {
        String dow = group.path(0).path("day").asText();
        if (day.getDayOfWeek().name().equalsIgnoreCase(dow) || day.toString().equals(dow)) {
          if (periods != null && periods.isArray()) return;
          periods = group;
        }
      }
    }
    // A lunch break or overnight shift cannot be encoded by the single-window solver.
    if (periods == null || !periods.isArray() || periods.size() != 1) return;
    var span = periods.get(0);
    int start = minute(span.path("opens")), end = minute(span.path("closes"));
    if (start < 0 || end <= start) return;
    String id = place.path("poiId").asText(), url = hit.path("url").asText();
    var facts = new ArrayList<ObjectNode>();
    OfficialSources.add(facts, id, day, url, "open", start, false);
    OfficialSources.add(facts, id, day, url, "close", end, false);
    var evidence = ctx.withObject("/evidence").withArray(key);
    for (var f : facts) evidence.add(f.put("sourceType", "BRAVE_LOCAL"));
    ctx.withObject("/facts").set(key, OfficialSources.reconcile(evidence, id, day));
    ctx.withObject("/searchSubjects").put(key, id);
    var logs = ctx.path("tools");
    if (!logs.isEmpty()) ((ObjectNode) logs.path(logs.size() - 1)).put("resultCount", 1);
  }
}
