package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Planner.*;
import static org.assertj.core.api.Assertions.*;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:graph;MODE=PostgreSQL",
      "AMAP_KEY=",
      "MODEL_KEY=",
      "WEATHER_ENABLED=false",
      "BRAVE_KEY="
    })
class PlannerTest {
  @Autowired Planner planner;

  static Brief sample() {
    return new Brief(
        "江汉路",
        LocalDate.now(ZONE).plusDays(1),
        840,
        1020,
        160,
        "咖啡",
        "拍照",
        "",
        "",
        false,
        false,
        false,
        false,
        false);
  }

  @Test
  void replacesOnlyOneStop() throws Exception {
    var b = sample();
    var result = planner.run(new Request(b, List.of(), List.of(), List.of(), List.of()));
    assertThat(result.stops()).extracting(Stop::type).contains("咖啡", "拍照");
    assertThat(result.positions()).hasSize(result.stops().size());
    assertThat(result.positions().values()).allMatch(Planner.Position::estimated);
    var keep = result.stops().stream().skip(1).map(Stop::id).toList();
    var skip = List.of(result.stops().getFirst().id());
    var next = planner.run(new Request(b, keep, skip, List.of(), List.of()));
    assertThat(next.stops())
        .extracting(Stop::id)
        .containsAll(keep)
        .doesNotContainAnyElementsOf(skip);
  }

  @Test
  void hardLimits() throws Exception {
    int valid = 0;
    for (String area : List.of("江汉路", "光谷广场", "楚河汉街", "东湖听涛"))
      for (int start : List.of(540, 780, 1080))
        for (int budget : List.of(0, 80, 200))
          for (boolean indoor : List.of(true, false)) {
            var b =
                new Brief(
                    area,
                    sample().date(),
                    start,
                    start + 180,
                    budget,
                    "咖啡",
                    "拍照",
                    "书店",
                    "少走路",
                    indoor,
                    false,
                    false,
                    false,
                    false);
            var p = planner.run(new Request(b, List.of(), List.of(), List.of(), List.of()));
            if (p.stops().isEmpty()) {
              assertThat(p.tip()).isNotBlank();
              continue;
            }
            valid++;
            assertThat(p.cost()).isLessThanOrEqualTo(budget);
            int t = start;
            for (var s : p.stops()) {
              assertThat(s.start()).isGreaterThanOrEqualTo(t + s.walk());
              assertThat(s.end()).isLessThanOrEqualTo(b.end());
              assertThat(s.walk()).isLessThanOrEqualTo(12);
              if (indoor) assertThat(s.indoor()).isTrue();
              assertThat(s.type()).isNotEqualTo("书店");
              t = s.end() + 10;
            }
          }
    assertThat(valid).isPositive();
  }
}
