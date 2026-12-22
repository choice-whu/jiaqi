package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.jsoup.Jsoup;

// Each approved prefix belongs to one venue. Neither search engines nor models can add hosts.
final class OfficialSources {
  static final Map<String, String> ROOTS =
      Map.of(
          "湖北美术馆", "https://wlt.hubei.gov.cn/hbmoa/",
          "江汉关博物馆", "https://www.jhgmuseum.com/",
          "湖北省博物馆", "https://www.hbww.org.cn/");
  static final HttpClient CLIENT =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(3))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  static final Pattern RANGE =
      Pattern.compile(
          "(?:开放时间|开馆时间|参观时间)[^0-9]{0,20}([0-2]?\\d:[0-5]\\d)\\s*[-至—~–]+\\s*([0-2]?\\d:[0-5]\\d)");
  static final Pattern LAST = Pattern.compile("([0-2]?\\d:[0-5]\\d)\\s*(?:后)?停止(?:入馆|入场|检票|入园)");
  static final Pattern PRICE = Pattern.compile("(?:成人票价?|门票价格)[:为]?\\s*(\\d{1,4})元");

  static boolean allowed(String venue, String url) {
    if (!ROOTS.containsKey(venue)
        || !(url.startsWith(ROOTS.get(venue))
            || (venue.equals("湖北省博物馆") && url.startsWith("https://hbww.org.cn/")))
        || url.length() > 350) return false;
    try {
      var u = URI.create(url);
      return u.normalize().equals(u)
          && u.getRawPath().matches("/[a-zA-Z0-9_/.-]*")
          && !u.getRawPath().contains("..")
          && u.getQuery() == null
          && u.getFragment() == null;
    } catch (Exception e) {
      return false;
    }
  }

  static boolean publicAddress(InetAddress ip) {
    if (ip.isAnyLocalAddress()
        || ip.isLoopbackAddress()
        || ip.isSiteLocalAddress()
        || ip.isLinkLocalAddress()
        || ip.isMulticastAddress()) return false;
    var b = ip.getAddress();
    if (b.length == 16) return (b[0] & 224) == 32;
    int a = b[0] & 255, c = b[1] & 255;
    return a > 0 && a < 224 && !(a == 100 && c >= 64 && c <= 127) && !(a == 192 && c == 0);
  }

  record Page(List<Tools.Link> links, List<ObjectNode> facts) {}

  static Page read(Tools tools, String name, String subject, String url, LocalDate day)
      throws Exception {
    if (!allowed(name, url)) throw new IOException("UNTRUSTED_SOURCE");
    return parsePage(name, subject, url, day, fetch(tools, URI.create(url)));
  }

  private static String fetch(Tools tools, URI uri) throws Exception {
    for (var ip : InetAddress.getAllByName(uri.getHost()))
      if (!publicAddress(ip)) throw new IOException("UNTRUSTED_SOURCE");
    tools.quota.take("OFFICIAL", 100);
    var request =
        HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(5))
            .header("Accept", "text/html")
            .header("User-Agent", "Jiaqi/2.1 public venue hours")
            .build();
    var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var input = response.body();
        var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      if (response.statusCode() != 200
          || !response
              .headers()
              .firstValue("Content-Type")
              .orElse("")
              .toLowerCase(Locale.ROOT)
              .matches("text/html(?:;.*)?")) throw new IOException("UNTRUSTED_SOURCE");
      byte[] bytes;
      try {
        bytes = pool.submit(() -> input.readNBytes(524289)).get(4, TimeUnit.SECONDS);
      } finally {
        input.close();
      }
      if (bytes.length > 524288) throw new IOException("oversize");
      return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  // Only an operator may associate a public business page with an AMap ID.
  // Neither the model, the user nor the search service supplies a URL to fetch.
  static String merchantUrl(Tools tools, String poiId) {
    if (!poiId.matches("[A-Za-z0-9_-]{3,40}")) return "";
    try {
      String config = tools.setting("MERCHANT_PAGES");
      if (config.isBlank()) return "";
      String url = JSON.readTree(config).path(poiId).asText("");
      URI u = URI.create(url);
      if (!"https".equals(u.getScheme())
          || u.getHost() == null
          || !u.getHost().matches("[A-Za-z0-9.-]+[.][A-Za-z]{2,}")
          || u.getUserInfo() != null
          || u.getPort() != -1
          || u.getQuery() != null
          || u.getFragment() != null
          || !u.normalize().equals(u)
          || url.length() > 512) return "";
      return url;
    } catch (Exception bad) {
      return "";
    }
  }

  static Page merchant(Tools tools, JsonNode poi, LocalDate day) throws Exception {
    String url = merchantUrl(tools, poi.path("poiId").asText());
    if (url.isEmpty()) throw new IOException("UNTRUSTED_SOURCE");
    return parseMerchant(poi, day, url, fetch(tools, URI.create(url)));
  }

  static Page parseMerchant(JsonNode poi, LocalDate day, String url, String html) {
    var matched = new ArrayList<JsonNode>();
    for (var script : Jsoup.parse(html, url).select("script[type=application/ld+json]")) {
      try {
        JsonNode root = JSON.readTree(script.data());
        if (root.has("@graph")) root = root.get("@graph");
        for (var item : root.isArray() ? root : JSON.createArrayNode().add(root)) {
          if (!item.has("openingHoursSpecification")) continue;
          var profile =
              obj("title", item.get("name"), "postal_address", item.get("address"), "url", url);
          if (MerchantHours.matches(poi, profile)) matched.add(item);
        }
      } catch (IOException | RuntimeException invalid) {
        /* Ignore malformed publisher data. */
      }
    }
    Page unknown = new Page(List.of(), List.of());
    if (matched.size() != 1) return unknown;
    var item = matched.getFirst();
    var regular = item.get("openingHoursSpecification");
    var chosen = new ArrayList<JsonNode>();
    boolean special = false;
    for (var section : List.of(regular, item.path("specialOpeningHoursSpecification"))) {
      if (section.isMissingNode()) continue;
      for (var row : section.isArray() ? section : JSON.createArrayNode().add(section)) {
        boolean dated = section != regular;
        if (dated && !(row.hasNonNull("validFrom") && row.hasNonNull("validThrough")))
          return unknown;
        try {
          if (row.hasNonNull("validFrom")
              && day.isBefore(LocalDate.parse(row.path("validFrom").asText()))) continue;
          if (row.hasNonNull("validThrough")
              && day.isAfter(LocalDate.parse(row.path("validThrough").asText()))) continue;
        } catch (DateTimeException invalid) {
          return unknown;
        }
        var days = row.path("dayOfWeek");
        if (!days.isMissingNode()) {
          boolean applies = false;
          for (var d : days.isArray() ? days : JSON.createArrayNode().add(days))
            if (d.asText()
                .replaceFirst("^https?://schema[.]org/", "")
                .equalsIgnoreCase(day.getDayOfWeek().name())) applies = true;
          if (!applies) continue;
        }
        if (dated && !special) {
          chosen.clear();
          special = true;
        }
        chosen.add(row);
      }
    }
    if (chosen.size() != 1) return unknown;
    var row = chosen.getFirst();
    int open = MerchantHours.minute(row.path("opens")),
        close = MerchantHours.minute(row.path("closes"));
    String subject = poi.path("poiId").asText();
    var facts = new ArrayList<ObjectNode>();
    if (open == 0 && close == 0) add(facts, subject, day, url, "closed", true, special);
    else if (open >= 0 && close > open) {
      add(facts, subject, day, url, "open", open, special);
      add(facts, subject, day, url, "close", close, special);
      add(facts, subject, day, url, "closed", false, special);
    }
    return new Page(List.of(), facts);
  }

  static Page parsePage(String name, String subject, String url, LocalDate day, String html) {
    var doc = Jsoup.parse(html, url);
    doc.select("script,style,iframe,noscript,template,[hidden],form").remove();
    var links = new LinkedHashMap<String, Tools.Link>();
    var facts = new ArrayList<ObjectNode>();
    String text = doc.text().replace('：', ':').replace('　', ' ').replaceAll("\\s+", " ");
    if (!text.contains(name) || !allowed(name, url)) return new Page(List.of(), List.of());
    for (var a : doc.select("a[href]")) {
      String title = a.hasAttr("title") ? a.attr("title") : a.text();
      String target = a.absUrl("href");
      if (!target.equals(url)
          && allowed(name, target)
          && title.length() <= 100
          && title.matches(".*(参观|入馆|预约|开放|开馆|闭馆|暂停|恢复|展讯|延期).*"))
        links.putIfAbsent(target, new Tools.Link(title, target));
    }
    var ranked =
        links.values().stream()
            .sorted(
                Comparator.comparingInt(
                    (Tools.Link l) -> l.title().matches(".*(闭馆|暂停|恢复|调整).*") ? 0 : 1))
            .limit(8)
            .toList();
    // Only a dated statement can establish availability for a specific date.
    var article = doc.selectFirst("article,.TRS_Editor,.article-content");
    String body = article == null ? text : article.text().replace('：', ':');
    // Open-ended closure notices stay blocking until a newer reopening notice is observed.
    if (doc.title().matches(".*(闭馆|暂停开放|恢复开放|恢复开馆).*")) {
      var change =
          Pattern.compile(
                  "(20\\d\\d)年(\\d{1,2})月(\\d{1,2})日(?:[（(]周.[）)])?起(?:临时)?(闭馆|暂停开放|恢复开放|恢复开馆)")
              .matcher(body.replaceAll("\\s+", ""));
      while (change.find()) {
        LocalDate from;
        try {
          from =
              LocalDate.of(
                  Integer.parseInt(change.group(1)),
                  Integer.parseInt(change.group(2)),
                  Integer.parseInt(change.group(3)));
        } catch (DateTimeException e) {
          continue;
        }
        boolean closed = !change.group(4).startsWith("恢复");
        if (from.isAfter(day) || closed && !(body.contains("另行") || body.contains("另定"))) continue;
        add(facts, subject, day, url, "closureNotice", closed, true);
        var f = facts.getLast();
        f.put("appliesFrom", from.toString()).putNull("appliesTo").put("confidence", "NOTICE");
        break;
      }
    }
    String date =
        "(?:"
            + day
            + "|"
            + day.getYear()
            + "年0?"
            + day.getMonthValue()
            + "月0?"
            + day.getDayOfMonth()
            + "日)";
    var dated =
        Pattern.compile(
                date
                    + "(?:[（(]周.[）)])?\\s*(?:当天|当日|起)?\\s*(?:临时|正常|全天)?(闭馆|暂停开放|开放时间|正常开放|开馆时间|开放)")
            .matcher(body);
    boolean applies = dated.find();
    // Do not transfer an adjacent date's ticket, hours or entry rules to this day.

    if (applies) {
      String state = dated.group(1);
      add(facts, subject, day, url, "closed", state.matches("闭馆|暂停开放"), true);
      int end = body.indexOf("。", dated.start());
      body =
          body.substring(
              dated.start(),
              end < 0
                  ? Math.min(body.length(), dated.start() + 130)
                  : Math.min(end, dated.start() + 130));
    } else if (!url.equals(ROOTS.get(name))
        && !("湖北省博物馆".equals(name) && url.endsWith("/fuwu/index.html"))
        && !url.endsWith("/home/index.html")
        && !url.endsWith("/site-home.html")
        && !doc.title().matches(".*(参观须知|服务指南|开放时间|参观指南).*")) return new Page(ranked, facts);
    if (applies) {
      var nextDate =
          Pattern.compile("20[0-9]{2}(?:年|-)[0-9]{1,2}(?:月|-)[0-9]{1,2}日?").matcher(body);
      if (nextDate.find() && nextDate.find()) body = body.substring(0, nextDate.start());
    }
    // This service page also advertises paid performances and exemptions for special
    // groups. Restrict everyday admission facts to the individual-visitor policy.
    if (!applies && "湖北省博物馆".equals(name) && url.endsWith("/fuwu/index.html")) {
      int start = body.indexOf("散客可");
      int end = start < 0 ? -1 : body.indexOf("3、", start);
      if (start < 0 || end <= start || end - start > 2500) return new Page(ranked, facts);
      body = body.substring(start, end);
      int seasonal = body.indexOf("暑期");
      if (seasonal > 0) {
        if (day.getMonthValue() == 7 || day.getMonthValue() == 8) {
          // A yearless summer exception cannot confirm an opening on the requested day.
          body = body.substring(0, seasonal).replaceAll("[0-9]{1,2} *: *[0-9]{2}", "");
        } else body = body.substring(0, seasonal);
      }
    }
    var ranges = RANGE.matcher(body);
    while (ranges.find()) {
      int open = minutes(ranges.group(1)), close = minutes(ranges.group(2));
      if (open < close && close <= 1440) {
        add(facts, subject, day, url, "open", open, applies);
        add(facts, subject, day, url, "close", close, applies);
      }
    }
    var last = LAST.matcher(body);
    while (last.find())
      if (minutes(last.group(1)) < 1440)
        add(facts, subject, day, url, "lastEntry", minutes(last.group(1)), applies);
    var prices = PRICE.matcher(body);
    while (prices.find())
      add(facts, subject, day, url, "ticketFen", Integer.parseInt(prices.group(1)) * 100, applies);
    if (Pattern.compile("免费(?:开放|参观|入馆)|门票免费").matcher(body).find())
      add(facts, subject, day, url, "ticketFen", 0, applies);
    if (body.matches("(?s).*(须预约|必须预约|实名预约|预约入馆|进行预约|需要预约).*"))
      add(facts, subject, day, url, "reservation", true, applies);
    if (body.contains("无需预约") || body.contains("免预约"))
      add(facts, subject, day, url, "reservation", false, applies);
    else if (body.contains("预约")) add(facts, subject, day, url, "reservation", true, applies);
    if (!applies && day.getDayOfWeek() == DayOfWeek.MONDAY && body.contains("周一闭馆"))
      add(facts, subject, day, url, "closed", true, false);
    return new Page(ranked, facts);
  }

  static int minutes(String time) {
    var s = time.split(":");
    return Integer.parseInt(s[0]) * 60 + Integer.parseInt(s[1]);
  }

  static void add(
      List<ObjectNode> facts,
      String subject,
      LocalDate day,
      String url,
      String field,
      Object value,
      boolean exact) {
    if (facts.size() >= 24
        || facts.stream()
            .anyMatch(
                f ->
                    f.path("field").asText().equals(field)
                        && f.path("value").asText().equals(value.toString()))) return;
    var start = now();
    facts.add(
        obj(
            "id",
            id(),
            "subjectId",
            subject,
            "field",
            field,
            "value",
            value,
            "unit",
            field.equals("ticketFen")
                ? "fen/person"
                : value instanceof Integer ? "minuteOfDay" : "boolean",
            "sourceType",
            "OFFICIAL",
            "sourceRef",
            url,
            "observedAt",
            start,
            "expiresAt",
            start.plusMinutes(30),
            "appliesFrom",
            exact ? day : null,
            "appliesTo",
            exact ? day : null,
            "confidence",
            exact ? "DATED" : "REGULAR",
            "conflict",
            false));
  }

  static ObjectNode reconcile(JsonNode list, String subject, LocalDate day) {
    var out = obj();
    var conflicts = out.putArray("conflicts");
    Map<String, List<ObjectNode>> fields = new TreeMap<>();
    for (var f : list) {
      if (!subject.equals(f.path("subjectId").asText())
          || !time(f.path("expiresAt").asText()).isAfter(now())
          || f.hasNonNull("appliesFrom")
              && day.isBefore(LocalDate.parse(f.path("appliesFrom").asText()))
          || f.hasNonNull("appliesTo")
              && day.isAfter(LocalDate.parse(f.path("appliesTo").asText()))) continue;
      fields.computeIfAbsent(f.path("field").asText(), k -> new ArrayList<>()).add((ObjectNode) f);
    }
    for (var e : fields.entrySet()) {
      var group = e.getValue();
      boolean dated = group.stream().anyMatch(f -> f.hasNonNull("appliesFrom"));
      group.forEach(f -> f.put("conflict", false).put("selected", false));
      if (e.getKey().equals("closureNotice")) {
        String latest =
            group.stream()
                .map(f -> f.path("appliesFrom").asText())
                .max(String::compareTo)
                .orElseThrow();
        group.removeIf(f -> !f.path("appliesFrom").asText().equals(latest));
      }
      if (dated) group.removeIf(f -> !f.hasNonNull("appliesFrom"));
      if (group.stream().map(f -> f.get("value")).distinct().count() != 1) {
        conflicts.add(e.getKey());
        group.forEach(f -> f.put("conflict", true));
        continue;
      }
      group.forEach(f -> f.put("selected", true));
      out.set(e.getKey(), group.getFirst().get("value"));
      if (dated) out.put(e.getKey() + "Dated", true);
    }
    if (out.path("closureNotice").asBoolean() && !out.path("closedDated").asBoolean())
      out.put("closed", true);
    out.put(
        "verified",
        conflicts.isEmpty()
            && !out.path("closed").asBoolean()
            && List.of("closed", "open", "close", "ticketFen", "lastEntry", "reservation").stream()
                .allMatch(k -> out.path(k + "Dated").asBoolean()));
    return out;
  }
}
