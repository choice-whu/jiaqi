package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Store.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.Callable;
import org.springframework.stereotype.Component;

@Component
class Gateway {
  final Tools tools;
  final Store db;

  Gateway(Tools tools, Store db) {
    this.tools = tools;
    this.db = db;
  }

  record Branch(
      String poiId, String name, String address, Tools.Point point, String today, String weekly) {
    Branch(String id, String name, String address, Tools.Point point) {
      this(id, name, address, point, "", "");
    }

    static Branch from(JsonNode item, Tools.Point point) {
      return new Branch(
          item.path("id").asText(),
          item.path("name").asText(),
          item.path("address").asText(""),
          point,
          item.at("/business/opentime_today").asText(""),
          item.at("/business/opentime_week").asText(""));
    }
  }

  record Direction(
      int seconds,
      int walk,
      long fare,
      String mode,
      boolean walkEstimated,
      long lastDeparture,
      long departure) {}

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  static boolean wuhan(JsonNode item) {
    var pt = Tools.coordinates(item);
    if (pt == null || !(pt.lng() > 113.6 && pt.lng() < 115.1 && pt.lat() > 29.9 && pt.lat() < 31.4))
      return false;
    String district = item.path("adcode").asText(""),
        city = item.path("citycode").asText(""),
        name = item.path("cityname").asText("");
    return (!district.isBlank() || !city.isBlank() || !name.isBlank())
        && (district.isBlank() || district.matches("4201[0-9]{2}"))
        && (city.isBlank() || city.equals("027") || city.equals("27"))
        && (name.isBlank() || Set.of("武汉市", "武汉").contains(name));
  }

  Branch resolve(String name, Place anchor) throws Exception {
    boolean nearby = anchor != null && Set.of("咖啡", "书店", "美食").contains(anchor.type());
    var data =
        nearby
            ? tools.amap(
                "/place/around",
                "location="
                    + anchor.lng()
                    + ","
                    + anchor.lat()
                    + "&radius=450&sortrule=distance&page_size=8&keywords="
                    + enc(anchor.type()))
            : tools.amap(
                "/place/text", "region=420100&city_limit=true&page_size=8&keywords=" + enc(name));
    Map<String, Branch> hits = new LinkedHashMap<>();
    for (var item : data.path("pois")) {
      String label = item.path("name").asText(), id = item.path("id").asText();
      var point = Tools.coordinates(item);
      if (id.isBlank()
          || label.isBlank()
          || label.length() > 80
          || label.matches(".*(停业|装修中|停车场|已关闭).*")
          || point == null
          || !wuhan(item)) continue;
      if (nearby
          && Math.hypot((point.lng() - anchor.lng()) * 96000, (point.lat() - anchor.lat()) * 111000)
              > 450) continue;
      if (!nearby && anchor == null && !name.equals(label)) continue;
      if (!nearby && anchor != null)
        try {
          Tools.matchPlace(anchor, name, JSON.createArrayNode().add(item));
        } catch (IOException ignored) {
          continue;
        }
      hits.put(id, Branch.from(item, point));
      if (nearby) break;
    }
    if (hits.size() != 1) throw new IOException(hits.isEmpty() ? "NO_MATCH" : "AMBIGUOUS");
    return hits.values().iterator().next();
  }

  Direction route(Branch a, Branch b, boolean transit, int people, long departure)
      throws Exception {
    if (a.poiId.equals(b.poiId))
      return new Direction(0, 0, 0, "WALK", false, Long.MAX_VALUE, departure);
    var path = transit ? "/direction/transit/integrated" : "/direction/walking";
    var data =
        tools.amap(
            path,
            "origin="
                + a.point.pair()
                + "&destination="
                + b.point.pair()
                + (transit
                    ? "&city=420100&cityd=420100&date="
                        + TripAgent.date(departure).toLocalDate()
                        + "&time="
                        + enc(TripAgent.date(departure).toLocalTime().withSecond(0).toString())
                    : ""));
    var item = data.at(transit ? "/route/transits/0" : "/route/paths/0");
    int seconds = item.path("duration").asInt(-1);
    if (seconds <= 0 || seconds > 21600) throw new IOException("NO_ROUTE");
    if (!transit)
      return new Direction(seconds, seconds, 0, "WALK", false, Long.MAX_VALUE, departure);
    return transit(item, seconds, people, departure);
  }

  static Direction transit(JsonNode item, int seconds, int people, long departure)
      throws Exception {
    int distance = item.path("walking_distance").asInt(-1);
    long fare =
        new java.math.BigDecimal(item.path("cost").asText()).movePointRight(2).longValueExact();
    if (distance < 0 || fare < 0 || fare > 100000) throw new IOException("NO_ROUTE");
    long walk = 0, meters = 0, elapsed = 0, last = Long.MAX_VALUE;
    boolean estimate = item.path("segments").isEmpty();
    for (var part : item.path("segments")) {
      var w = part.path("walking");
      if (!w.isEmpty()) {
        int duration = w.path("duration").asInt(-1), m = w.path("distance").asInt(-1);
        if (duration < 0 || m < 0) estimate = true;
        else {
          walk += duration;
          meters += m;
          elapsed += duration;
        }
      }
      var bus = part.at("/bus/buslines/0");
      if (bus.isObject()) {
        String end = bus.path("end_time").asText().replace(":", "");
        if (end.matches("([01][0-9]|2[0-3])[0-5][0-9]")) {
          long limit =
              TripAgent.date(departure)
                  .toLocalDate()
                  .atTime(Integer.parseInt(end.substring(0, 2)), Integer.parseInt(end.substring(2)))
                  .atZone(WH)
                  .toEpochSecond();
          last = Math.min(last, limit - elapsed);
        }
        elapsed += Math.max(0, bus.path("duration").asInt());
      }
    }
    estimate |= meters != distance || walk > seconds || distance > 0 && walk == 0;
    if (estimate) throw new IOException("NO_ROUTE");
    return new Direction(seconds, (int) walk, fare * people, "TRANSIT", estimate, last, departure);
  }

  List<Branch> nearby(Place center, String type, int radius) throws Exception {
    var data =
        tools.amap(
            "/place/around",
            "location="
                + center.lng()
                + ","
                + center.lat()
                + "&radius="
                + radius
                + "&sortrule=distance&page_size=12&keywords="
                + enc(
                    switch (type) {
                      case "看展" -> "博物馆|美术馆";
                      case "散步" -> "公园";
                      case "拍照" -> "风景名胜";
                      default -> type;
                    }));
    var result = new LinkedHashMap<String, Branch>();
    for (var item : data.path("pois")) {
      String name = item.path("name").asText(),
          id = item.path("id").asText(),
          address = item.path("address").asText("");
      var point = Tools.coordinates(item);
      if (!id.matches("[A-Za-z0-9_-]{3,40}")
          || name.isBlank()
          || name.length() > 80
          || address.isBlank()
          || address.length() > 120
          || !wuhan(item)
          || name.matches(".*(停业|装修中|停车场|已关闭|入口|出口|卫生间).*")
          || point == null
          || !(Math.hypot(
                  (point.lng() - center.lng()) * 96000, (point.lat() - center.lat()) * 111000)
              <= radius)) continue;
      result.putIfAbsent(id, Branch.from(item, point));
    }
    return result.values().stream()
        .sorted(Comparator.comparingInt(b -> b.weekly().isBlank() && b.today().isBlank() ? 1 : 0))
        .toList();
  }

  static String key(String type) {
    return switch (type) {
      case "AMAP", "OSM", "OSRM" -> "map";
      case "BRAVE", "BRAVE_LOCAL", "OFFICIAL" -> "web";
      default -> type.toLowerCase(Locale.ROOT);
    };
  }

  static int cap(String type) {
    return switch (type) {
      case "AMAP" -> 20;
      case "OSM" -> 1;
      case "OSRM" -> 3;
      case "MODEL" -> 3;
      case "OFFICIAL" -> 5;
      case "BRAVE", "BRAVE_LOCAL" -> 6;
      default -> 2;
    };
  }

  void reserve(ObjectNode ctx, String provider) throws IOException {
    String job = ctx.path("jobId").asText();
    if (ctx.has("deadline") && now().plusSeconds(2).isAfter(time(ctx.path("deadline").asText())))
      throw new IOException("QUOTA_EXCEEDED");
    if (!ctx.path("permissions").path(key(provider)).asBoolean()) throw new IOException("DENIED");
    boolean ok =
        Boolean.TRUE.equals(
            db.tx.execute(
                t -> {
                  var current =
                      db.rows(
                          "select id from jq_planning_job where id=? and attempts=? and"
                              + " state='RUNNING' and deadline>current_timestamp and"
                              + " lease_until>current_timestamp for update",
                          job,
                          ctx.path("attempt").asInt());
                  if (current.isEmpty()
                      || db.count(
                              "select count(*) from jq_tool_call where job_id=? and provider=?",
                              job,
                              provider)
                          >= cap(provider)) return false;
                  db.update(
                      "insert into jq_tool_call(id,job_id,provider) values(?,?,?)",
                      id(),
                      job,
                      provider);
                  return true;
                }));
    if (!ok) throw new IOException("QUOTA_EXCEEDED");
  }

  <T> T call(ObjectNode ctx, String provider, String subject, Callable<T> fn) {
    var start = now();
    String flag = key(provider);
    T result = null;
    String status = "OK", error = "";
    if (!ctx.path("permissions").path(flag).asBoolean()) status = "DENIED";
    else if (Research.remaining(ctx)
        < (provider.equals("MODEL") ? 18 : provider.equals("WEATHER") ? 13 : 10))
      status = "QUOTA_EXCEEDED";
    else if (!tools.agentCapabilities().get(flag)
        || provider.equals("BRAVE") && tools.setting("BRAVE_KEY").isBlank()) status = "DISABLED";
    else
      try {
        DailyQuota.meter.set(p -> reserve(ctx, p));
        result = fn.call();
      } catch (Exception ex) {
        error =
            ex instanceof javax.net.ssl.SSLHandshakeException
                ? "TLS_FAILURE"
                : ex instanceof java.net.http.HttpTimeoutException
                        || ex instanceof java.util.concurrent.TimeoutException
                    ? "TIMEOUT"
                    : switch (String.valueOf(ex.getMessage())) {
                      case "INVALID_ACTION",
                          "UNTRUSTED_SOURCE",
                          "NO_MATCH",
                          "AMBIGUOUS",
                          "NO_ROUTE" ->
                          ex.getMessage();
                      case "QUOTA_EXCEEDED", "daily limit" -> "QUOTA_EXCEEDED";
                      default -> "UPSTREAM";
                    };
        status = error.equals("QUOTA_EXCEEDED") ? error : "UNAVAILABLE";
      } finally {
        DailyQuota.meter.remove();
      }
    io.micrometer.core.instrument.Metrics.timer(
            "jiaqi.tool.duration", "provider", provider, "status", status)
        .record(Duration.between(start, now()));
    synchronized (ctx) {
      ctx.withArray("tools")
          .add(
              obj(
                  "status",
                  status,
                  "provider",
                  provider,
                  "subject",
                  subject,
                  "observedAt",
                  start,
                  "validUntil",
                  start.plusMinutes(30),
                  "elapsedMs",
                  Duration.between(start, now()).toMillis(),
                  "errorCode",
                  error));
    }
    return result;
  }
}
