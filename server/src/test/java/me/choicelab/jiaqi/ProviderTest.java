package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProviderTest {
  @Test
  void exactSubjectHttpsOnlyAndNoEntities() throws Exception {
    String xml =
        "<rss><channel><item><title>江汉</title><link>https://test.example/poem</link></item>"
            + "<item><title>江汉关博物馆</title><link>http://test.example/1</link></item>"
            + "<item><title>江汉关博物馆</title><link>https://user@test.example/2</link></item>"
            + "<item><title>公告</title><description>江汉关博物馆开馆</description><link>https://test.example/3</link></item></channel></rss>";
    assertThat(Tools.rssLinks(xml, "江汉关博物馆"))
        .extracting(Tools.Link::url)
        .containsExactly("https://test.example/3");
    assertThatThrownBy(() -> Tools.rssLinks("<!DOCTYPE rss>" + xml, "江汉关博物馆"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void keysOverridePublicProviders() {
    var env =
        new MockEnvironment()
            .withProperty("OSM_ENABLED", "true")
            .withProperty("BING_RSS_ENABLED", "true");
    var tools = new Tools(JSON, env, null);
    assertThat(tools.agentCapabilities()).containsEntry("web", false).containsEntry("map", false);
    env.setProperty("AMAP_KEY", "unit");
    env.setProperty("BRAVE_KEY", "unit");
    assertThat(tools.searchProvider()).isEqualTo("BRAVE");
    assertThat(tools.agentCapabilities()).containsEntry("web", true).containsEntry("map", true);
  }

  @Test
  void rejectPrivateRemoteAndStalePoints() throws Exception {
    var pt = OpenMap.CENTERS.get("江汉路");
    var data =
        obj(
            "osm3s",
            obj("timestamp_osm_base", Instant.now().minusSeconds(10)),
            "elements",
            List.of(
                obj(
                    "type",
                    "node",
                    "id",
                    1,
                    "lat",
                    pt.lat(),
                    "lon",
                    pt.lng(),
                    "tags",
                    obj("name", "店", "amenity", "cafe")),
                obj(
                    "type",
                    "node",
                    "id",
                    2,
                    "lat",
                    pt.lat(),
                    "lon",
                    pt.lng(),
                    "tags",
                    obj("name", "私", "amenity", "cafe", "access", "private")),
                obj(
                    "type",
                    "way",
                    "id",
                    3,
                    "center",
                    obj("lat", 31.2, "lon", 114.3),
                    "tags",
                    obj("name", "远", "shop", "books"))));
    assertThat(OpenMap.valid(data, pt).hits()).hasSize(1);
    data.set("osm3s", obj("timestamp_osm_base", Instant.now().minus(Duration.ofDays(3))));
    assertThatThrownBy(() -> OpenMap.valid(data, pt)).isInstanceOf(IOException.class);
  }

  @Test
  void rejectUnreachableOrDistantRoadSnaps() {
    var ctx = obj("brief", obj("departAt", "2027-01-01T15:00+08:00"));
    var rows = List.of(obj("distance", 1), obj("distance", 110), obj("distance", 5));
    var data =
        obj(
            "durations",
            List.of(List.of(0, 30, 33.2), List.of(20, 0, 40), Arrays.asList(null, 20, 0)),
            "sources",
            rows,
            "destinations",
            rows);
    OpenMap.matrix(ctx, List.of("a", "b", "c"), data);
    assertThat(ctx.path("matrix").size()).isEqualTo(1);
    assertThat(ctx.at("/matrix/a:c/0/seconds").asInt()).isEqualTo(34);
  }

  @Test
  void embeddingBoundsAndExplicitOptIn() {
    assertThat(PreferenceRecall.positive("我不喜欢咖啡")).isFalse();
    assertThat(PreferenceRecall.positive("她最喜欢逛书店")).isFalse();
    float[] v = new float[512];
    v[412] = 1;
    assertThat(LocalEmbeddings.unpack(LocalEmbeddings.pack(v))).isEqualTo(v);
    assertThatThrownBy(() -> LocalEmbeddings.unpack("AAAA"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> LocalEmbeddings.unpack(LocalEmbeddings.pack(new float[512])))
        .isInstanceOf(IllegalArgumentException.class);
    var vocab = obj("[CLS]", 101, "[SEP]", 102, "[UNK]", 100, "我", 1, "wo", 2, "##rd", 3);
    assertThat(LocalEmbeddings.tokenize("我Word", vocab)).containsExactly(101, 1, 2, 3, 102);
    var ids = LocalEmbeddings.tokenize("我".repeat(200), vocab);
    assertThat(ids).hasSize(128);
    assertThat(ids[127]).isEqualTo(102);
  }

  @Test
  void localRoutesRequireExactCoordinatesAndRemainEstimates() {
    var ctx =
        obj(
            "brief",
            obj("departAt", "2027-01-01T15:00+08:00"),
            "places",
            obj(
                "a",
                obj("poiId", "OSM:node:1", "point", obj("lng", 114.28, "lat", 30.58)),
                "b",
                obj("poiId", "OSM:node:2", "point", obj("lng", 114.29, "lat", 30.58))));
    var data =
        obj(
            "source",
            Instant.now().minusSeconds(30),
            "points",
            obj("OSM:node:1", List.of(114.28, 30.58), "OSM:node:2", List.of(114.29, 30.58)),
            "meters",
            obj("OSM:node:1", obj("OSM:node:2", 1200)));
    assertThat(OpenMap.applyDistances(data, ctx, List.of("a", "b"))).isTrue();
    assertThat(ctx.at("/matrix/a:b/0/seconds").asInt()).isEqualTo(1000);
    assertThat(ctx.at("/matrix/a:b/0/walkEstimated").asBoolean()).isTrue();
    assertThat(ctx.at("/matrix/b:a").isMissingNode()).isTrue();
    ctx.remove("matrix");
    ctx.withObject("/places/a/point").put("lat", 30.581);
    OpenMap.applyDistances(data, ctx, List.of("a", "b"));
    assertThat(ctx.has("matrix")).isFalse();
    data.put("source", Instant.now().minus(Duration.ofDays(3)).toString());
    assertThat(OpenMap.applyDistances(data, ctx, List.of("a", "b"))).isFalse();
  }

  @Test
  void exaOnlyReturnsRelatedHttpsLeads() throws Exception {
    String text =
        "Title: 湖北省博物馆\n"
            + "URL: https://hbww.org.cn/fuwu/index.html\n"
            + "Highlights:\n"
            + "门票免费\n\n"
            + "Title: 杜甫的诗\n"
            + "URL: https://example.org/a\n"
            + "Title: 湖北省博物馆\n"
            + "URL: file:///tmp/file";
    String payload =
        obj("id", 1, "result", obj("content", List.of(obj("type", "text", "text", text))))
            .toString();
    assertThat(Tools.exaLinks("event: message\ndata: " + payload + "\n\n", "湖北省博物馆"))
        .extracting(Tools.Link::url)
        .containsExactly("https://hbww.org.cn/fuwu/index.html");
    assertThatThrownBy(() -> Tools.exaLinks("{\"id\":1,\"error\":{}}", "测试"))
        .isInstanceOf(IOException.class);
    assertThat(
            OfficialSources.allowed("湖北省博物馆", "https://hbww.org.cn.evil.example/fuwu/index.html"))
        .isFalse();
    assertThat(OfficialSources.allowed("湖北省博物馆", "https://hbww.org.cn/fuwu/index.html")).isTrue();
  }

  @Test
  void latestOwnerChoiceWinsAndFeedbackCannotOverride() {
    assertThat(
            PreferenceRecall.avoid(
                List.of(
                    obj("content", "咖啡", "sourceId", "feedback"),
                    obj("content", "尽量避开咖啡"),
                    obj("content", "咖啡"))))
        .containsExactly("咖啡");
    assertThat(PreferenceRecall.avoid(List.of(obj("content", "咖啡"), obj("content", "尽量避开咖啡"))))
        .isEmpty();
    assertThat(PreferenceRecall.positive("尽量避开咖啡")).isFalse();
  }

  @Test
  void separateGeneralAdmissionFromShowPricesAndConcessions() {
    String name = "湖北省博物馆", url = "https://hbww.org.cn/fuwu/index.html";
    var day = LocalDate.parse("2027-01-12");
    String text =
        name
            + " 演出票价180元。2、散客可实名预约，开放时间9:00-17:00，16:00后停止入馆，门票免费。暑期开放时间8:30-17:30。3、老人免预约。演出成人票价60元。";
    var page = OfficialSources.parsePage(name, "d3", url, day, text);
    var facts = OfficialSources.reconcile(JSON.valueToTree(page.facts()), "d3", day);
    assertThat(facts.path("ticketFen").asInt(-1)).isZero();
    assertThat(facts.path("reservation").asBoolean()).isTrue();
    assertThat(facts.path("lastEntry").asInt()).isEqualTo(960);
    assertThat(facts.path("open").asInt()).isEqualTo(540);
    assertThat(facts.path("verified").asBoolean()).isFalse();
    assertThat(facts.path("conflicts").size()).isZero();
  }

  @Test
  void adjacentDatesDoNotLeakIntoEvidence() {
    String name = "湖北美术馆", url = "https://wlt.hubei.gov.cn/hbmoa/";
    var day = LocalDate.parse("2027-01-12");
    var page =
        OfficialSources.parsePage(
            name, "d4", url, day, name + " 2027年1月12日正常开放，2027年1月13日开放时间9:00-16:00，门票免费。");
    var facts = OfficialSources.reconcile(JSON.valueToTree(page.facts()), "d4", day);
    assertThat(facts.has("ticketFen")).isFalse();
    assertThat(facts.has("open")).isFalse();
  }
}
