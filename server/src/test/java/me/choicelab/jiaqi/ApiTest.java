package me.choicelab.jiaqi;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:api;MODE=PostgreSQL", "COOKIE_SECURE=false"})
@AutoConfigureMockMvc
class ApiTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate db;
  @Autowired Jobs jobs;

  @Autowired DailyQuota quota;

  @RepeatedTest(10)
  void concurrentRequestsShareTheDailyLimit() throws Exception {
    db.update("delete from provider_usage where provider in ('TEST','ANOTHER')");
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var calls =
          java.util.stream.IntStream.range(0, 30)
              .mapToObj(
                  i ->
                      pool.submit(
                          () -> {
                            try {
                              quota.take("TEST", 7);
                              return 1;
                            } catch (java.io.IOException exhausted) {
                              return 0;
                            }
                          }))
              .toList();
      int successes = 0;
      for (var call : calls) successes += call.get();
      assertThat(successes).isEqualTo(7);
      assertThatThrownBy(() -> quota.take("TEST", 7)).isInstanceOf(java.io.IOException.class);
      quota.take("ANOTHER", 1);
    }
  }

  private Cookie visitor() throws Exception {
    return mvc.perform(get("/api/config").header("X-Jiaqi", "1"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getCookie("jiaqi");
  }

  String create(Cookie cookie, UUID id) throws Exception {
    var create = new Api.Create(id, PlannerTest.sample(), null, null, false);
    return mvc.perform(
            post("/api/jobs")
                .cookie(cookie)
                .header("X-Jiaqi", "1")
                .contentType("application/json")
                .content(json.writeValueAsBytes(create)))
        .andExpect(status().isAccepted())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  @Test
  void idempotentAndPrivate() throws Exception {
    Cookie owner = visitor(), other = visitor();
    UUID id = UUID.randomUUID();
    create(owner, id);
    create(owner, id);
    assertThat(
            db.queryForObject(
                "select count(*) from outings where id=?", Integer.class, id.toString()))
        .isOne();
    String path = "/api/jobs/" + id;
    mvc.perform(get(path).cookie(other).header("X-Jiaqi", "1")).andExpect(status().isNotFound());
    mvc.perform(delete(path).cookie(owner)).andExpect(status().isForbidden());
    mvc.perform(delete(path).cookie(other).header("X-Jiaqi", "1")).andExpect(status().isOk());
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () ->
                mvc.perform(get(path).cookie(owner).header("X-Jiaqi", "1"))
                    .andExpect(jsonPath("$.phase").value("done")));
    var response =
        mvc.perform(post(path + "/share").cookie(owner).header("X-Jiaqi", "1").content("{}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    mvc.perform(
            post("/api/shared")
                .cookie(other)
                .header("X-Jiaqi", "1")
                .contentType("application/json")
                .content(response))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.brief").doesNotExist())
        .andExpect(jsonPath("$.budget").doesNotExist())
        .andExpect(jsonPath("$.checks").doesNotExist())
        .andExpect(jsonPath("$.positions").doesNotExist())
        .andExpect(jsonPath("$.stops").isArray());
    db.update("update outings set expires=1 where id=?", id.toString());
    mvc.perform(
            post("/api/shared")
                .cookie(other)
                .header("X-Jiaqi", "1")
                .contentType("application/json")
                .content(response))
        .andExpect(status().isNotFound());
  }

  @Test
  void recoversAbandonedWorkAndErasesExpiredData() throws Exception {
    String id = UUID.randomUUID().toString();
    var req = new Planner.Request(PlannerTest.sample(), List.of(), List.of(), List.of(), List.of());
    db.update(
        "insert into outings(id,owner_id,created,phase,request,attempts,lease)"
            + " values(?,?,?,'working',?,1,1)",
        id,
        "test",
        System.currentTimeMillis(),
        json.writeValueAsString(req));
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () ->
                assertThat(
                        db.queryForObject("select phase from outings where id=?", String.class, id))
                    .isEqualTo("done"));
    assertThat(db.queryForObject("select attempts from outings where id=?", Integer.class, id))
        .isEqualTo(2);
    db.update("update outings set created=0 where id=?", id);
    jobs.cleanup();
    assertThat(db.queryForObject("select count(*) from outings where id=?", Integer.class, id))
        .isZero();
  }

  @Test
  void rejectsOversizedAndCrossSiteWrites() throws Exception {
    mvc.perform(
            post("/api/jobs").cookie(visitor()).header("X-Jiaqi", "1").content("x".repeat(8200)))
        .andExpect(status().isPayloadTooLarge());
    mvc.perform(
            post("/api/jobs")
                .cookie(visitor())
                .header("X-Jiaqi", "1")
                .header("Sec-Fetch-Site", "cross-site")
                .content("{}"))
        .andExpect(status().isForbidden());
  }
}
