package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class LivePlanningTest {
  @Test
  void noSubstitutionOnPermissionOrModelFailure() {
    var tools =
        new Tools(
            JSON,
            new MockEnvironment()
                .withProperty("AMAP_KEY", "unit")
                .withProperty("BRAVE_KEY", "unit")
                .withProperty("MODEL_KEY", "unit")
                .withProperty("MODEL_URL", "https://api.deepseek.com/chat/completions")
                .withProperty("MODEL_NAME", "unit"),
            null);
    var x = obj("permissions", obj("map", true, "web", false, "model", true));
    assertThat(LivePlanning.ready(x, tools)).isFalse();
    assertThat(x.path("outcome").asText()).isEqualTo("PERMISSION_REQUIRED");
    assertThat(x.path("candidates").size()).isZero();
    x =
        obj(
            "brief",
            obj("area", "江汉路"),
            "permissions",
            obj("map", true, "web", true, "model", true),
            "deadline",
            now().plusSeconds(3),
            "candidates",
            List.of(obj("planId", id())));
    new Research(new Gateway(tools, null)).decide(x);
    assertThat(x.path("outcome").asText()).isEqualTo("MODEL_UNAVAILABLE");
    assertThat(x.has("action")).isFalse();
    assertThat(x.path("candidates").size()).isZero();
  }

  @Test
  void noDistanceGuessAndNoCatalogPrices() {
    var x = AgentDecisionTest.ctx();
    var in = input(x, List.of("j1", "j2"));
    assertThat(in.legs().get(1).mode()).isEqualTo("UNKNOWN");
    assertThat(Solver.solve(in).upper()).isNull();
    assertThat(LivePlanning.checkRoute(x, in)).contains("坐标");
    x.set(
        "places",
        obj(
            "j1",
            obj("poiId", "A", "name", "甲", "point", obj("lng", 114, "lat", 30)),
            "j2",
            obj("poiId", "B", "name", "乙", "point", obj("lng", 114.1, "lat", 30))));
    assertThat(LivePlanning.checkRoute(x, in)).contains("路线");
  }

  @Test
  void noSearchResultForAnotherBranch() {
    var x =
        obj(
            "trace",
            List.of(obj("actor", "MODEL")),
            "tools",
            List.of(obj("provider", "AMAP", "status", "OK")),
            "candidates",
            List.of(obj("stops", List.of(obj("placeRef", "m1", "poiId", "ID2")))),
            "searchSubjects",
            obj("m1", "ID1"));
    LivePlanning.finish(x);
    assertThat(x.path("outcome").asText()).isEqualTo("SEARCH_INCOMPLETE");
    assertThat(x.path("candidates").size()).isZero();
  }

  @Test
  void merchantRequiresExactBranchAddressAndNeverAttestsAdmission() {
    var ctx = AgentDecisionTest.ctx();
    ctx.set("places", obj("c", obj("poiId", "A", "name", "测试咖啡（东湖店）", "address", "东湖路123号")));
    var when = Research.day(ctx).getDayOfWeek().name();
    var span = obj("day", when, "opens", "09:00", "closes", "17:30");
    var addr = obj("addressLocality", "武汉市", "streetAddress", "东湖路321号");
    var hit =
        obj(
            "title",
            "测试咖啡(东湖店)",
            "postal_address",
            addr,
            "url",
            "https://example.org/store",
            "opening_hours",
            obj("days", List.of(List.of(span))));
    var data = obj("results", List.of(hit));
    MerchantHours.attach(ctx, "c", data);
    assertThat(ctx.has("facts")).isFalse();
    ((ObjectNode) data.at("/results/0/postal_address")).put("streetAddress", "东湖路123号");
    MerchantHours.attach(ctx, "c", data);
    assertThat(ctx.at("/facts/c/open").asInt()).isEqualTo(540);
    assertThat(ctx.at("/facts/c/close").asInt()).isEqualTo(1050);
    assertThat(ctx.at("/facts/c/verified").asBoolean(true)).isFalse();
    assertThat(ctx.at("/evidence/c/0/sourceType").asText()).isEqualTo("BRAVE_LOCAL");
    ctx.remove("facts");
    ((ObjectNode) data.at("/results/0/opening_hours/days/0/0")).put("closes", "02:00");
    MerchantHours.attach(ctx, "c", data);
    assertThat(ctx.has("facts")).isFalse();
  }

  @Test
  void storeWebsiteMatchesBranchAndHonorsDatedClosure() {
    var poi = obj("poiId", "AMAP1", "name", "测试分店", "address", "江汉路100号");
    var spec = obj("dayOfWeek", "https://schema.org/Saturday", "opens", "10:00", "closes", "20:30");
    var item =
        obj(
            "name",
            "测试分店",
            "address",
            obj("streetAddress", "江汉路100号", "addressLocality", "武汉市"),
            "openingHoursSpecification",
            List.of(spec),
            "specialOpeningHoursSpecification",
            obj(
                "validFrom",
                "2027-01-09",
                "validThrough",
                "2027-01-09",
                "opens",
                "00:00",
                "closes",
                "00:00"));
    String html = "<script type='application/ld+json'>" + item + "</script>";
    String url = "https://example.org/branch";
    var day = LocalDate.of(2027, 1, 9);
    var closure = OfficialSources.parseMerchant(poi, day, url, html).facts();
    assertThat(closure).hasSize(1);
    assertThat(closure.getFirst().path("field").asText()).isEqualTo("closed");
    assertThat(closure.getFirst().path("appliesFrom").asText()).isEqualTo("2027-01-09");
    assertThat(OfficialSources.parseMerchant(poi, day.plusWeeks(1), url, html).facts()).hasSize(3);
    assertThat(OfficialSources.parseMerchant(poi, day.plusDays(1), url, html).facts()).isEmpty();
    poi.put("address", "江汉路101号");
    assertThat(OfficialSources.parseMerchant(poi, day, url, html).facts()).isEmpty();
  }

  @Test
  void settingsAreDefaultsOnly() {
    var rows =
        List.of(
            obj("tag", "defaultWalk", "content", "单段步行上限15分钟"),
            obj("tag", "defaultBudget", "content", "总预算320元"),
            obj("tag", "defaultIndoor", "content", "只选室内"),
            obj("tag", "defaultModes", "content", "步行和公交"),
            obj("tag", "defaultCount", "content", "安排3站"));
    var x = obj("brief", obj("indoor", false, "budget", obj("unlimited", true)));
    PersonalDefaults.apply(x, rows);
    assertThat(x.at("/brief/maxWalkMinutesPerLeg").asInt()).isEqualTo(15);
    assertThat(x.at("/brief/budget/amountFen").isMissingNode()).isTrue();
    assertThat(x.at("/brief/modes/1").asText()).isEqualTo("TRANSIT");
    assertThat(x.at("/brief/count").asInt()).isEqualTo(3);
    assertThat(x.at("/brief/indoor").asBoolean()).isFalse();
    assertThat(PersonalDefaults.valid("defaultWalk", "单段步行上限721分钟")).isFalse();
  }
}
