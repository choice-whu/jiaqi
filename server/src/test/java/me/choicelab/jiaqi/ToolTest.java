package me.choicelab.jiaqi;

import static java.nio.charset.StandardCharsets.UTF_8;
import static me.choicelab.jiaqi.Planner.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;

class ToolTest {
  HttpServer server;
  MockEnvironment environment;
  AtomicInteger backupCalls = new AtomicInteger();
  ObjectMapper json = new ObjectMapper().findAndRegisterModules();
  Planner planner;
  AtomicInteger legs = new AtomicInteger();
  volatile boolean invalid, slow, rain;

  @BeforeEach
  void setup() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          if (slow && path.equals("/weather"))
            try {
              Thread.sleep(6000);
            } catch (InterruptedException ignored) {
            }
          String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
          String query = URLDecoder.decode(exchange.getRequestURI().toString(), UTF_8);
          String response =
              switch (path) {
                case "/weather" ->
                    "{\"daily\":{\"time\":[\""
                        + PlannerTest.sample().date()
                        + "\"],\"precipitation_probability_max\":["
                        + (rain ? 90 : 10)
                        + "]}}";
                case "/model" -> {
                  String text =
                      body.contains("index")
                          ? (invalid ? "{\"index\":999}" : "{\"index\":0}")
                          : "{\"interests\":[\"拍照\",\"咖啡\",\"bogus\"],\"indoor\":false,\"nearby\":false,\"search\":true}";
                  yield json.writeValueAsString(
                      Map.of("choices", List.of(Map.of("message", Map.of("content", text)))));
                }
                case "/search" ->
                    "{\"web\":{\"results\":[{\"url\":\"javascript:alert(0)\",\"title\":\"bad\"},{\"url\":\"https://example.org/\",\"title\":\"OK\",\"description\":\""
                        + query
                        + "\"}]}}";
                case "/place/text" ->
                    "{\"status\":\"1\",\"pois\":[{\"name\":\"江汉关大楼外景\",\"location\":\"114.2927,30.5778\"},{\"name\":\"江汉路步行街\",\"location\":\"114.2894,30.5804\"},{\"name\":\"江汉关博物馆\",\"location\":\"114.2927,30.5778\"}]}";
                case "/place/around" ->
                    "{\"status\":\"1\",\"pois\":[{\"id\":\"POI_TEST_1\",\"adcode\":\"420102\",\"address\":\"隔离测试路1号\",\"name\":\"测试咖啡店\",\"location\":\"114.2898,30.5792\"}]}";
                case "/direction/walking" ->
                    "{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":\""
                        + (legs.incrementAndGet() == 1 ? 3600 : 300)
                        + "\"}]}}";
                default -> "{}";
              };
          if (query.contains("私人")) response = "{}";
          byte[] bytes = response.getBytes(UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          try (var out = exchange.getResponseBody()) {
            out.write(bytes);
          }
        });
    server.start();
    var base = "http://127.0.0.1:" + server.getAddress().getPort();
    var env =
        new MockEnvironment()
            .withProperty("MODEL_URL", base + "/model")
            .withProperty("MODEL_KEY", "test")
            .withProperty("MODEL_NAME", "test")
            .withProperty("BRAVE_KEY", "test")
            .withProperty("SEARCH_URL", base + "/search")
            .withProperty("AMAP_KEY", "test")
            .withProperty("AMAP_URL", base)
            .withProperty("WEATHER_ENABLED", "true")
            .withProperty("WEATHER_URL", base + "/weather");
    environment = env;
    planner = new Planner(new Tools(json, env, org.mockito.Mockito.mock(DailyQuota.class)), json);
  }

  @Test
  void emailRequiresBothSettingsAndProviderReceipt() throws Exception {
    var tools =
        new Tools(json, environment, org.mockito.Mockito.mock(DailyQuota.class)) {
          @Override
          com.fasterxml.jackson.databind.JsonNode call(
              String endpoint, Map<String, String> headers, Object body) {
            assertThat(endpoint).isEqualTo("https://api.resend.com/emails");
            assertThat(headers.get("Idempotency-Key")).isEqualTo("jiaqi/test");
            return Store.obj();
          }
        };
    var service = new Identity(null, null, tools);
    environment.setProperty("RESEND_API_KEY", "test-only");
    assertThat(service.mail()).isFalse();
    environment.setProperty("MAIL_FROM", "sender@example.org");
    assertThat(service.mail()).isTrue();
    assertThatThrownBy(() -> service.sendVerification("test", "test@example.org", "000000"))
        .isInstanceOf(Store.Problem.class);
  }

  @Test
  void amapHoursRequireUnambiguousWindowAndNeverProveReservations() {
    var place = Store.obj("poiId", "abc", "weekly", "09:00-11:00;12:00-19:00");
    var ctx =
        Store.obj(
            "brief",
            Store.obj("departAt", "2027-01-12T11:00+08:00"),
            "places",
            Store.obj("k", place));
    MerchantHours.amap(ctx, "k");
    assertThat(ctx.has("facts")).isFalse();
    ((com.fasterxml.jackson.databind.node.ObjectNode) ctx.at("/places/k"))
        .put("weekly", "周一至周日 09:00-19:00");
    MerchantHours.amap(ctx, "k");
    assertThat(ctx.at("/facts/k/close").asInt()).isEqualTo(1140);
    assertThat(ctx.at("/facts/k/verified").asBoolean()).isFalse();
    assertThat(ctx.at("/evidence/k/0/sourceType").asText()).isEqualTo("AMAP");
  }

  @Test
  void regionAndSearchIdentity() {
    var hit = Store.obj("location", "114.3,30.5", "citycode", "027");
    assertThat(Gateway.wuhan(hit)).isTrue();
    assertThat(Gateway.wuhan(hit.put("adcode", "420200"))).isFalse();
    assertThat(Gateway.wuhan(hit.put("adcode", "420102").put("cityname", "黄石市"))).isFalse();
    assertThat(Gateway.wuhan(hit.put("cityname", "武汉市").put("location", "NaN,30.5"))).isFalse();
    assertThat(Gateway.wuhan(Store.obj("location", "114.3,30.5"))).isFalse();
    assertThat(Tools.mentions(Store.obj("title", "ABC 咖啡<em>（东湖店）</em>"), "abc咖啡(东湖店)")).isTrue();
    assertThat(Tools.mentions(Store.obj("title", "ABC咖啡(汉街店)"), "abc咖啡(东湖店)")).isFalse();
  }

  @Test
  void v2BoundedMapDiscoveryAndSearchCannotAttest() throws Exception {
    var tools = new Tools(json, environment, org.mockito.Mockito.mock(DailyQuota.class));
    var gateway = new Gateway(tools, null);
    var research = new Research(gateway);
    var ctx =
        Store.obj(
            "brief",
            Store.obj(
                "area",
                "江汉路",
                "departAt",
                "2027-01-09T10:00+08:00",
                "latestArrival",
                "2027-01-09T20:00+08:00"),
            "permissions",
            Store.obj("map", true, "web", true));
    assertThat(research.searchPlaces(ctx, "咖啡")).isEqualTo("ADDED_1");
    assertThat(research.searchPlaces(ctx, "咖啡")).isEqualTo("ADDED_0");
    var key = ctx.path("dictionary").fieldNames().next();
    assertThat(key).startsWith("m");
    assertThat(TripAgent.place(ctx, key).name()).isEqualTo("测试咖啡店");
    research.execute(ctx, new Research.Action("webSearch", key), "POLICY");
    assertThat(ctx.at("/links/0/url").asText()).isEqualTo("https://example.org/");
    assertThat(ctx.path("facts").isMissingNode()).isTrue();
    var in = TripAgent.input(ctx, List.of(key));
    assertThat(Solver.solve(in).validation()).isEqualTo("UNKNOWN");
  }

  @Test
  void deniedToolsNeverInvokeProvider() {
    var tools = new Tools(json, environment, org.mockito.Mockito.mock(DailyQuota.class));
    var gateway = new Gateway(tools, null);
    var ctx = Store.obj("permissions", Store.obj());
    for (String provider : List.of("MODEL", "AMAP", "BRAVE", "WEATHER", "OFFICIAL"))
      gateway.call(
          ctx,
          provider,
          "public",
          () -> {
            throw new AssertionError("denied call");
          });
    assertThat(ctx.path("tools").size()).isEqualTo(5);
    for (var entry : ctx.path("tools"))
      assertThat(entry.path("status").asText()).isEqualTo("DENIED");
  }

  @AfterEach
  void close() {
    server.stop(0);
  }

  Plan run() throws Exception {
    var b =
        new Brief(
            "江汉路",
            PlannerTest.sample().date(),
            840,
            1020,
            160,
            "咖啡",
            "拍照",
            "",
            "私人",
            false,
            false,
            true,
            true,
            true);
    return planner.run(new Request(b, List.of(), List.of(), List.of(), List.of()));
  }

  @Test
  void landmarkLookupUsesKnownNamesAndNearestValidPoint() throws Exception {
    var choices =
        json.readTree(
            """
            [
              {"name":"江汉关大楼停车场","location":"114.2927,30.5778"},
              {"name":"江汉关大楼","location":"bad,coordinate"},
              {"name":"江汉关大楼","location":"114.30,30.58"},
              {"name":"江汉关大楼","location":"114.297,30.576"}
            ]
            """);
    var p = Catalog.find("j1");
    assertThat(Tools.matchPlace(p, p.name(), choices)).isEqualTo(new Tools.Point(114.297, 30.576));
  }

  @Test
  void rejectsUnrelatedOrDistantResultsEvenWhenTheyContainTheName() throws Exception {
    var choices =
        json.readTree(
            """
            [
              {"name":"汉秀剧场外广场售票处","location":"114.3467,30.5570"},
              {"name":"汉秀剧场","location":"114.50,30.55"}
            ]
            """);
    var p = Catalog.find("h5");
    assertThatThrownBy(() -> Tools.matchPlace(p, p.name(), choices))
        .isInstanceOf(IOException.class);
  }

  @Test
  void replanAfterLongWalkAndSanitizeSearch() throws Exception {
    var p = run();
    assertThat(p.rounds()).as("routes %s calls %s", p.stops(), legs.get()).isBetween(2, 3);
    assertThat(p.stops()).extracting(Stop::name).contains("测试咖啡店");
    assertThat(p.stops()).anyMatch(Stop::measured);
    assertThat(p.checks()).anyMatch(s -> s.contains("完成比选"));
    assertThat(p.links()).extracting(Tools.Link::title).containsExactly("OK");
  }

  @Test
  void outOfRangeChoiceCannotInjectPlace() throws Exception {
    invalid = true;
    var p = run();
    assertThat(p.checks()).anyMatch(s -> s.contains("比选失败"));
    assertThat(p.stops()).isNotEmpty();
  }

  @Test
  void rainLimitsActivities() throws Exception {
    rain = true;
    var p = run();
    assertThat(p.stops()).isNotEmpty().allMatch(Stop::indoor);
    assertThat(p.checks()).anyMatch(s -> s.contains("90%"));
  }

  @Test
  void throttledForecastNeverUsesBackup() throws Exception {
    server.createContext(
        "/backup",
        exchange -> {
          backupCalls.incrementAndGet();
          var time = PlannerTest.sample().date().atTime(12, 0).atZone(ZONE).toInstant().toString();
          var data = Map.of("next_6_hours", Map.of("details", Map.of("precipitation_amount", 1.2)));
          byte[] bytes =
              json.writeValueAsBytes(
                  Map.of(
                      "properties",
                      Map.of("timeseries", List.of(Map.of("time", time, "data", data)))));
          exchange.sendResponseHeaders(200, bytes.length);
          try (var stream = exchange.getResponseBody()) {
            stream.write(bytes);
          }
        });
    server.createContext(
        "/limit",
        exchange -> {
          exchange.sendResponseHeaders(429, -1);
          exchange.close();
        });
    var base = "http://127.0.0.1:" + server.getAddress().getPort();
    environment.setProperty("WEATHER_URL", base + "/limit");
    environment.setProperty("BACKUP_WEATHER_URL", base + "/backup");
    var tools = new Tools(json, environment, org.mockito.Mockito.mock(DailyQuota.class));
    assertThatThrownBy(() -> tools.forecast(PlannerTest.sample())).isInstanceOf(IOException.class);
    assertThat(backupCalls.get()).isZero();
    assertThatThrownBy(() -> Tools.windowForecast(json.createArrayNode(), PlannerTest.sample()))
        .isInstanceOf(IOException.class);
  }

  @Test
  void forecastTimeoutStillProducesRoute() throws Exception {
    slow = true;
    var p = run();
    assertThat(p.checks()).anyMatch(s -> s.contains("暂时查不到"));
    assertThat(p.stops()).isNotEmpty();
  }
}
