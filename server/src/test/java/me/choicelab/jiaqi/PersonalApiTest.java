package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:personal;MODE=PostgreSQL",
      "COOKIE_SECURE=false",
      "WEATHER_ENABLED=false",
      "AMAP_KEY=",
      "BRAVE_KEY=",
      "MODEL_KEY="
    })
@AutoConfigureMockMvc
class PersonalApiTest {
  @Autowired MockMvc mvc;
  @Autowired Store db;
  Cookie a, b;

  Cookie guest() throws Exception {
    return mvc.perform(get("/api/v2/config").header("X-Jiaqi", "1"))
        .andReturn()
        .getResponse()
        .getCookie("jiaqi");
  }

  @BeforeEach
  void init() throws Exception {
    a = guest();
    b = guest();
  }

  ObjectNode call(
      Cookie who, String method, String url, ObjectNode body, int expected, String key, int rev)
      throws Exception {
    var r =
        request(org.springframework.http.HttpMethod.valueOf(method), "/api/v2/" + url)
            .cookie(who)
            .header("X-Jiaqi", "1")
            .header("Idempotency-Key", key)
            .contentType("application/json");
    if (rev > 0) r.header("If-Match", "\"" + rev + "\"");
    if (body != null) r.content(body.toString());
    var resp = mvc.perform(r).andReturn().getResponse();
    assertThat(resp.getStatus()).as(resp.getContentAsString()).isEqualTo(expected);
    return parse(resp.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
  }

  ObjectNode draft() {
    var day = now().toLocalDate().plusDays(1);
    return obj(
        "area",
        "江汉路",
        "departAt",
        day + "T15:00+08:00",
        "latestArrival",
        day + "T20:00+08:00",
        "budget",
        obj("amountFen", 30000),
        "count",
        1);
  }

  ObjectNode poll(String url, String expected) {
    return await()
        .atMost(Duration.ofSeconds(12))
        .until(
            () -> call(a, "GET", url, null, 200, id(), 0),
            r -> expected.equals(r.path("state").asText()));
  }

  @Test
  void isolateReplayAndFailClosed() throws Exception {
    String key = id();
    var req = obj("brief", draft(), "permissions", obj());
    var create = call(a, "POST", "outings", req, 202, key, 0);
    assertThat(call(a, "POST", "outings", req, 202, key, 0).toString())
        .isEqualTo(create.toString());
    call(a, "POST", "outings", obj(), 409, key, 0);
    String out = "outings/" + create.path("outingId").asText(),
        job = "jobs/" + create.path("jobId").asText();
    call(b, "GET", out, null, 404, id(), 0);
    call(b, "GET", job, null, 404, id(), 0);
    var row = poll(job, "FAILED");
    assertThat(row.path("outcome").asText()).isEqualTo("NOT_CONFIGURED");
    assertThat(row.path("message").asText()).contains("DeepSeek", "高德", "Brave");
    assertThat(row.has("candidates")).isFalse();
    call(a, "POST", out + "/jobs", obj(), 428, id(), 0);
    call(b, "DELETE", out, obj(), 404, id(), 1);
    call(a, "DELETE", out, obj(), 200, id(), 1);
    call(a, "GET", job, null, 404, id(), 0);
    assertThat(db.count("select count(*) from jq_tool_call")).isZero();
  }

  @Test
  void answerRevisesAndRevokeInvalidates() throws Exception {
    var b = draft();
    b.remove("budget");
    var q = call(a, "POST", "outings", obj("brief", b), 202, id(), 0);
    String job = "jobs/" + q.path("jobId").asText();
    var ask = poll(job, "WAITING_INPUT");
    var next =
        call(
            a,
            "POST",
            job + "/answers",
            obj("questionId", ask.at("/question/id"), "answer", obj("amountFen", 0)),
            202,
            id(),
            1);
    assertThat(next.path("revision").asInt()).isEqualTo(2);
    poll(job, "RESUMED");
    var result = poll("jobs/" + next.path("jobId").asText(), "FAILED");
    assertThat(result.has("candidates")).isFalse();
    var c = call(a, "PUT", "me/consents", obj("map", false), 200, id(), 0);
    assertThat(c.path("map").asBoolean(true)).isFalse();
  }

  @Test
  void legacyOnceAndOnlyOwner() throws Exception {
    var brief =
        new Planner.Request(
            PlannerTest.sample(), List.of(), List.of(), List.of(), List.of(), Map.of());
    db.update(
        "insert into outings(id,owner_id,created,phase,request) values(?,?,?,'done',?)",
        id(),
        hash(a.getValue()),
        System.currentTimeMillis(),
        JSON.writeValueAsString(brief));
    for (var user : List.of(b, a, a)) {
      var result = call(user, "POST", "legacy/import", obj("confirm", true), 200, id(), 0);
      if (user == b) assertThat(result.path("imported").asInt()).isZero();
    }
    assertThat(db.count("select count(*) from jq_outing where state='ARCHIVED'")).isOne();
  }
}
