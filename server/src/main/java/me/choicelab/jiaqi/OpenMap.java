package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Gateway.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

// Optional development provider. All points, including routing input, stay in WGS84.
// Query only the public district. Resolve personal place names against the result locally.
final class OpenMap {
  record Hit(String type, Branch branch) {}

  static final Map<String, Tools.Point> CENTERS =
      Map.of(
          "江汉路", new Tools.Point(114.284, 30.582),
          "东湖听涛", new Tools.Point(114.364, 30.568),
          "楚河汉街", new Tools.Point(114.335, 30.559),
          "光谷广场", new Tools.Point(114.401, 30.506));

  static boolean osm(String id) {
    return id.startsWith("OSM:");
  }

  static boolean isOsm(JsonNode x, String key) {
    return osm(x.path("places").path(key).path("poiId").asText());
  }

  static final String AGENT = "Jiaqi/2.1 (https://github.com/choice-whu/jiaqi)";
  private static long nextRequest;

  static synchronized void pace() throws InterruptedException {
    long wait = nextRequest - System.nanoTime();
    if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
    nextRequest = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1100);
  }

  static void discover(Gateway gateway, ObjectNode x) {
    if (x.has("openMap")) return;
    var center = CENTERS.get(brief(x).path("area").asText());
    if (center == null) return;
    var batch = cached(gateway.tools, brief(x).path("area").asText(), center);
    if (batch != null)
      x.withArray("tools")
          .add(
              obj(
                  "provider",
                  "OSM_CACHE",
                  "subject",
                  "district",
                  "status",
                  "OK",
                  "observedAt",
                  batch.at(),
                  "validUntil",
                  batch.at().plus(Duration.ofDays(2)),
                  "elapsedMs",
                  0,
                  "errorCode",
                  "",
                  "resultCount",
                  batch.hits().size()));
    else batch = gateway.call(x, "OSM", "district", () -> fetch(gateway.tools, center));
    if (batch != null) x.put("mapDataAt", batch.at().toString());
    List<Hit> hits = batch == null ? List.of() : batch.hits();
    x.set("openMap", JSON.valueToTree(hits));
    // Preserve catalog keys when the public name has an exact, unambiguous match.
    for (var p : ALL)
      if (p.area().equals(brief(x).path("area").asText())
          && !ownerStop(x, p.id())
          && !x.path("places").has(p.id())) {
        var matches = hits.stream().filter(h -> p.name().equals(h.branch.name())).toList();
        if (matches.size() == 1 && !x.has("previous"))
          x.withObject("/places").set(p.id(), JSON.valueToTree(matches.getFirst().branch));
      }
  }

  record Batch(Instant at, List<Hit> hits) {}

  static Batch cached(Tools tools, String district, Tools.Point center) {
    String dir = tools.setting("OSM_DIR");
    if (dir.isBlank() || !CENTERS.containsKey(district)) return null;
    try {
      var file = Path.of(dir).resolve(district + ".json");
      if (Files.size(file) > 524288) return null;
      return valid(JSON.readTree(Files.readAllBytes(file)), center);
    } catch (Exception unavailable) {
      return null;
    }
  }

  static Batch valid(JsonNode data, Tools.Point center) throws IOException {
    Instant at = Instant.parse(data.at("/osm3s/timestamp_osm_base").asText());
    var age = Duration.between(at, Instant.now());
    if (age.isNegative()
        || age.compareTo(Duration.ofDays(2)) >= 0
        || !data.path("elements").isArray()
        || data.has("remark")) throw new IOException("UPSTREAM");
    var hits = parseHits(data, center);
    if (hits.isEmpty()) throw new IOException("NO_MATCH");
    return new Batch(at, hits);
  }

  static Batch fetch(Tools tools, Tools.Point center) throws Exception {
    String prefix = "nwr(around:1500," + center.lat() + "," + center.lng() + ")";
    String q =
        "[out:json][timeout:9];("
            + prefix
            + "[\"amenity\"~\"^(cafe|restaurant)$\"][\"name\"];"
            + prefix
            + "[\"tourism\"~\"^(museum|attraction|gallery)$\"][\"name\"];"
            + prefix
            + "[\"shop\"=\"books\"][\"name\"];"
            + prefix
            + "[\"leisure\"=\"park\"][\"name\"];);out center 220;";
    pace();
    tools.quota.take("OSM", 40);
    var data =
        tools.call(
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter?data="
                + URLEncoder.encode(q, StandardCharsets.UTF_8),
            Map.of("User-Agent", AGENT),
            null);
    return valid(data, center);
  }

  static List<Hit> parseHits(JsonNode data, Tools.Point center) {
    var hits = new LinkedHashMap<String, Hit>();
    for (var item : data.path("elements")) {
      var t = item.path("tags");
      var coord = item.has("center") ? item.get("center") : item;
      double lon = coord.path("lon").asDouble(), lat = coord.path("lat").asDouble();
      String name = t.path("name:zh").asText(t.path("name").asText()).strip(),
          kind = item.path("type").asText();
      if (!Set.of("node", "way", "relation").contains(kind)
          || item.path("id").asLong() <= 0
          || name.isBlank()
          || name.length() > 80
          || !(Math.hypot((lat - center.lat()) * 111000, (lon - center.lng()) * 96000) < 1750)
          || "private".equals(t.path("access").asText())) continue;
      String category =
          switch (t.path("amenity").asText("")) {
            case "cafe" -> "咖啡";
            case "restaurant" -> "美食";
            default ->
                switch (t.path("tourism").asText("")) {
                  case "museum", "gallery" -> "看展";
                  case "attraction" -> "拍照";
                  default ->
                      "books".equals(t.path("shop").asText())
                          ? "书店"
                          : "park".equals(t.path("leisure").asText()) ? "散步" : "";
                };
          };
      if (category.isEmpty()) continue;
      String id = "OSM:" + kind + ":" + item.path("id").asLong();
      String addr =
          (t.path("addr:street").asText("") + t.path("addr:housenumber").asText("")).strip();
      if (addr.isEmpty() || addr.length() > 120)
        addr = String.format(Locale.ROOT, "地图标记 %.5f, %.5f · 门牌待查", lat, lon);
      hits.putIfAbsent(
          id, new Hit(category, new Branch(id, name, addr, new Tools.Point(lon, lat))));
    }
    return List.copyOf(hits.values());
  }

  static List<Branch> nearby(ObjectNode x, String type) {
    var hits = new ArrayList<Branch>();
    for (var hit : x.path("openMap"))
      if (type.equals(hit.path("type").asText()))
        hits.add(JSON.convertValue(hit.get("branch"), Branch.class));
    var pt = CENTERS.get(brief(x).path("area").asText());
    String focus = x.has("currentPlace") ? "current" : x.path("target").asText("");
    if (isOsm(x, focus))
      pt = JSON.convertValue(x.path("places").path(focus).path("point"), Tools.Point.class);
    var origin = pt;
    hits.sort(
        Comparator.comparingDouble(
            h ->
                Math.hypot(
                    (h.point().lng() - origin.lng()) * 96000,
                    (h.point().lat() - origin.lat()) * 111000)));
    return hits;
  }

  static Branch resolve(ObjectNode x, String name) {
    Branch match = null;
    for (var hit : x.path("openMap")) {
      var b = hit.get("branch");
      if (name.equals(b.path("name").asText())) {
        if (match != null) return null;
        match = JSON.convertValue(b, Branch.class);
      }
    }
    return match;
  }

  // A local table contains measured path lengths on a public street graph. The
  // connectors to the closest nodes and the assumed walking pace remain estimates.
  static boolean localWalk(String dir, ObjectNode x, List<String> keys) {
    String district = brief(x).path("area").asText();
    if (dir.isBlank() || !CENTERS.containsKey(district)) return false;
    try {
      var file = Path.of(dir).resolve(district + ".walk.json");
      if (Files.size(file) > 2100000) return false;
      return applyDistances(JSON.readTree(Files.readAllBytes(file)), x, keys);
    } catch (Exception unavailable) {
      return false;
    }
  }

  static boolean applyDistances(JsonNode data, ObjectNode x, List<String> keys) {
    var at = Instant.parse(data.path("source").asText());
    var age = Duration.between(at, Instant.now());
    if (age.isNegative()
        || age.compareTo(Duration.ofDays(2)) >= 0
        || !data.path("meters").isObject()) return false;
    var matched = new LinkedHashMap<String, String>();
    for (var key : keys) {
      var entry = x.path("places").path(key);
      var id = entry.path("poiId").asText();
      var coords = data.path("points").path(id);
      if (osm(id)
          && coords.size() == 2
          && coords.path(0).asDouble() == entry.at("/point/lng").asDouble()
          && coords.path(1).asDouble() == entry.at("/point/lat").asDouble()) matched.put(key, id);
    }
    int count = 0;
    for (var from : matched.entrySet())
      for (var to : matched.entrySet()) {
        if (from.getValue().equals(to.getValue())) continue;
        int meters = data.path("meters").path(from.getValue()).path(to.getValue()).asInt();
        if (meters <= 0 || meters > 20000) continue;
        var key = from.getKey() + ":" + to.getKey();
        if (x.path("matrix").has(key)) continue;
        int duration = (int) Math.ceil(meters / 1.2);
        var d =
            new Direction(
                duration, duration, 0, "WALK", true, Long.MAX_VALUE, seconds(brief(x), "departAt"));
        x.withObject("/matrix").set(key, JSON.valueToTree(List.of(d)));
        x.withObject("/walkMeters").put(key, meters);
        count++;
      }
    x.withArray("tools")
        .add(
            obj(
                "provider",
                "OSM_WALK",
                "status",
                "OK",
                "subject",
                "walkMatrix",
                "resultCount",
                count,
                "errorCode",
                "",
                "observedAt",
                at,
                "validUntil",
                at.plus(Duration.ofDays(2)),
                "elapsedMs",
                0));
    return true;
  }

  static void route(Gateway gateway, ObjectNode x) {
    var keys = new LinkedHashSet<String>();
    for (String k : List.of("origin", "current", "returnTo")) if (isOsm(x, k)) keys.add(k);
    for (var path : x.path("orders")) for (var k : strings(path)) if (isOsm(x, k)) keys.add(k);
    if (keys.size() < 2) return;
    boolean missing = false;
    for (var order : x.path("orders")) {
      var path = strings(order);
      for (int i = 0; i <= path.size(); i++) {
        String from = originFor(x, path, i), to = i == path.size() ? "returnTo" : path.get(i);
        if (keys.contains(from) && keys.contains(to) && !x.path("matrix").has(from + ":" + to))
          missing = true;
      }
    }
    if (!missing) return;
    var ids = keys.stream().sorted().toList();
    String signature = hash(ids.toString());
    if (x.path("tables").has(signature)) return;
    x.withObject("/tables").put(signature, true);
    if (localWalk(gateway.tools.setting("OSM_DIR"), x, ids)) return;
    if (x.path("onlineWalk").asBoolean()) return;
    x.put("onlineWalk", true);
    var result =
        gateway.call(
            x,
            "OSRM",
            "walkMatrix",
            () -> {
              var coordinates = new StringJoiner(";");
              for (String k : ids)
                coordinates.add(
                    JSON.convertValue(x.path("places").path(k).path("point"), Tools.Point.class)
                        .pair());
              pace();
              gateway.tools.quota.take("OSRM", 60);
              var data =
                  gateway.tools.call(
                      "https://routing.openstreetmap.de/routed-foot/table/v1/driving/"
                          + coordinates
                          + "?annotations=duration,distance",
                      Map.of("User-Agent", AGENT),
                      null);
              if (!data.path("code").asText().equals("Ok") || !data.path("durations").isArray())
                throw new IOException("NO_ROUTE");
              return data;
            });
    if (result != null) {
      matrix(x, ids, result);
      var logs = x.path("tools");
      ((ObjectNode) logs.path(logs.size() - 1)).put("resultCount", x.path("matrix").size());
    }
  }

  static void matrix(ObjectNode x, List<String> ids, JsonNode data) {
    for (int i = 0; i < ids.size(); i++)
      for (int n = 0; n < ids.size(); n++) {
        if (i == n) continue;
        var key = ids.get(i) + ":" + ids.get(n);
        int seconds = (int) Math.ceil(data.path("durations").path(i).path(n).asDouble(-1));
        if (seconds <= 0
            || seconds > 21600
            || data.path("sources").path(i).path("distance").asDouble(999) > 100
            || data.path("destinations").path(n).path("distance").asDouble(999) > 100) continue;
        var d =
            new Direction(
                seconds, seconds, 0, "WALK", false, Long.MAX_VALUE, seconds(brief(x), "departAt"));
        x.withObject("/matrix").set(key, JSON.valueToTree(List.of(d)));
      }
  }
}
