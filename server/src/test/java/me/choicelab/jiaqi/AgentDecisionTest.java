package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.OfficialSources.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AgentDecisionTest {
  static final String VENUE = "湖北美术馆", URL = ROOTS.get(VENUE);
  static final LocalDate DAY = LocalDate.of(2027, 1, 9);

  static ObjectNode ctx() {
    return obj(
        "brief",
        obj(
            "departAt",
            DAY + "T10:00+08:00",
            "latestArrival",
            DAY + "T20:00+08:00",
            "area",
            "江汉路",
            "budget",
            obj("amountFen", 50000)),
        "matrix",
        obj());
  }

  @Test
  void distinguishMissingSearchResultsFromUnavailableProvider() {
    assertThat(searchWarning(obj("status", "OK", "resultCount", 5))).isEmpty();
    assertThat(searchWarning(obj("status", "OK", "resultCount", 0))).contains("没有找到");
    assertThat(searchWarning(obj("status", "QUOTA_EXCEEDED"))).contains("调用上限");
    assertThat(searchWarning(obj("status", "UNAVAILABLE")))
        .contains("暂时不可用")
        .doesNotContain("没有找到");
  }

  @Test
  void walkTimeIsNotMeters() throws Exception {
    var data =
        obj(
            "cost",
            "2.5",
            "walking_distance",
            550,
            "segments",
            List.of(
                obj("walking", obj("distance", 300, "duration", 240)),
                obj("walking", obj("distance", 250, "duration", 195))));
    var d = Gateway.transit(data, 1200, 2, 0);
    assertThat(d.walk()).isEqualTo(435);
    assertThat(d.walkEstimated()).isFalse();
    assertThat(d.fare()).isEqualTo(500);
    data.remove("segments");
    assertThatThrownBy(() -> Gateway.transit(data, 1200, 2, 0))
        .isInstanceOf(java.io.IOException.class);
  }

  @Test
  void lastBusIncludesAccessTime() throws Exception {
    var d =
        Gateway.transit(
            obj(
                "cost",
                2,
                "walking_distance",
                50,
                "segments",
                List.of(
                    obj(
                        "walking",
                        obj("distance", 50, "duration", 60),
                        "bus",
                        obj("buslines", List.of(obj("end_time", "2100")))))),
            900,
            1,
            0);
    assertThat(date(d.lastDeparture()).toLocalTime()).isEqualTo(LocalTime.of(20, 59));
  }

  @Test
  void skipReconnectsAndPreservesLedger() {
    var x = ctx();
    x.set("actual", obj("j2", obj("SKIPPED", DAY + "T10:01+08:00")));
    x.set("paid", obj("j2", 2000));
    var in = input(x, List.of("j1", "j2", "j3"));
    assertThat(in.legs().get(1).mode()).isEqualTo("NONE");
    assertThat(in.legs().get(2).from()).isEqualTo("j1");
    assertThat(Solver.solve(in).lower()).isEqualTo(2000);
  }

  @Test
  void unknownTravelCannotGenerateSlackOrArrival() {
    var x = ctx();
    brief(x).put("scope", "ROUND_TRIP");
    var in = input(x, List.of("j1"));
    var plan = render(x, in, Solver.solve(in));
    for (var k : List.of("homeAt", "slackMinutes", "latestLeave", "finishAt"))
      assertThat(plan.path(k).isNull()).isTrue();
    assertThat(plan.at("/legs/0/seconds").isNull()).isTrue();
    assertThat(plan.at("/costFen/upper").isNull()).isTrue();
  }

  @Test
  void directedModesAccountForFareAndWalking() {
    var x = ctx();
    brief(x).set("budget", obj("amountFen", 0));
    var at = seconds(brief(x), "departAt") + 1500;
    x.set(
        "matrix",
        obj(
            "j1:j2",
            List.of(
                new Gateway.Direction(600, 600, 0, "WALK", false, Long.MAX_VALUE, at),
                new Gateway.Direction(200, 20, 500, "TRANSIT", false, Long.MAX_VALUE, at))));
    var in = input(x, List.of("j1", "j2"));
    assertThat(Routing.choose(x, in).legs().get(1).mode()).isEqualTo("WALK");
    assertThat(input(x, List.of("j2", "j1")).legs().get(1).verified()).isFalse();
  }

  @Test
  void functionArgumentsAreStrictlyBoundToMenu() throws Exception {
    var allowed = new Research.Action("webSearch", "d4");
    var menu = List.of(allowed);
    var fn = obj("name", "webSearch", "arguments", "{\"subject\":\"d4\"}");
    var result =
        obj(
            "choices",
            List.of(
                obj(
                    "message",
                    obj("tool_calls", List.of(obj("type", "function", "function", fn))))));
    assertThat(Research.decode(result, menu)).isEqualTo(allowed);
    for (String bad :
        List.of(
            "{\"subject\":\"origin\"}",
            "{\"subject\":\"d4\",\"url\":\"https://example.com\"}",
            "{\"subject\":\"d4\",\"subject\":\"d4\"}",
            "{\"subject\":\"d4\"}{}")) {
      ((ObjectNode) result.at("/choices/0/message/tool_calls/0/function")).put("arguments", bad);
      assertThatThrownBy(() -> Research.decode(result, menu))
          .isInstanceOf(java.io.IOException.class);
    }
  }

  @Test
  void sourceBoundaries() throws Exception {
    for (String bad :
        List.of(
            URL + "../secret",
            URL + "%2e%2e",
            URL + "?next=x",
            "https://127.0.0.1",
            "https://wlt.hubei.gov.cn.evil.org/hbmoa/")) assertThat(allowed(VENUE, bad)).isFalse();
    for (String host :
        List.of("127.0.0.1", "169.254.169.254", "::1", "fd00::1", "100.64.0.1", "192.168.1.1"))
      assertThat(publicAddress(java.net.InetAddress.getByName(host))).isFalse();
    assertThat(allowed("江汉关博物馆", URL)).isFalse();
  }

  @Test
  void regularFactsCannotOverrideConflictsOrExecuteScripts() {
    var page =
        parsePage(
            VENUE,
            "d4",
            URL,
            DAY,
            VENUE + " 开放时间 9:00—17:00，16:30停止入馆；16:00停止入馆。免费参观<script>成人票价100元</script>");
    JsonNode evidence = JSON.valueToTree(page.facts());
    var facts = reconcile(evidence, "d4", DAY);
    assertThat(facts.path("verified").asBoolean()).isFalse();
    assertThat(facts.has("lastEntry")).isFalse();
    assertThat(facts.path("ticketFen").asInt(-1)).isZero();
    assertThat(facts.path("conflicts").get(0).asText()).isEqualTo("lastEntry");
    assertThat(reconcile(evidence, "d3", DAY).has("open")).isFalse();
  }

  @Test
  void closureAndLaterReopening() {
    var list = JSON.createArrayNode();
    for (boolean closed : List.of(true, false)) {
      var page =
          parsePage(
              VENUE,
              "d4",
              URL + "notice.html",
              DAY,
              "<title>"
                  + VENUE
                  + (closed ? "临时闭馆" : "恢复开放")
                  + "</title><article>本馆于2027年1月"
                  + (closed ? "1日起闭馆，恢复另行通知" : "3日起恢复开放")
                  + "</article>");
      page.facts().forEach(list::add);
      assertThat(reconcile(list, "d4", DAY).path("closed").asBoolean()).isEqualTo(closed);
    }
  }

  @Test
  void datedFactsAndExpiry() {
    var page =
        parsePage(
            VENUE, "d4", URL, DAY, VENUE + " 2027年1月9日开放时间9:00-17:00，16:00停止入馆，成人票价20元，无需预约。");
    var list = JSON.createArrayNode();
    page.facts().forEach(list::add);
    var f = reconcile(list, "d4", DAY);
    assertThat(f.path("verified").asBoolean()).isTrue();
    assertThat(f.path("ticketFen").asInt()).isEqualTo(2000);
    assertThat(reconcile(list, "d4", DAY.plusDays(1)).has("ticketFen")).isFalse();
    list.forEach(n -> ((ObjectNode) n).put("expiresAt", now().minusHours(1).toString()));
    assertThat(reconcile(list, "d4", DAY).path("verified").asBoolean()).isFalse();
  }

  @Test
  void memoryDecaysAndRespectsExplicitExclusions() {
    var clock = now();
    var list =
        List.of(
            obj("content", "咖啡", "agreedAt", clock),
            obj("content", "散步", "sourceId", id(), "agreedAt", clock.minusDays(181)),
            obj("content", "书店", "agreedAt", clock.minusDays(90)),
            obj("content", "对方喜欢拍照", "agreedAt", clock));
    var matches = PreferenceRecall.retrieve(list, obj("exclude", List.of("咖啡")), clock);
    assertThat(matches).extracting(PreferenceRecall.Match::type).containsExactly("书店");
    assertThat(matches.getFirst().weight()).isBetween(25, 30);
  }
}
