package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Solver.*;
import static org.assertj.core.api.Assertions.*;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class SolverTest {
  static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-09T05:00:00Z"), Planner.ZONE);

  static long at(String t) {
    return LocalDate.now(CLOCK).atTime(LocalTime.parse(t)).atZone(Planner.ZONE).toEpochSecond();
  }

  static Visit v(String key, int minutes, int min, long fixed, long price, boolean known) {
    return new Visit(
        key,
        at("08:00"),
        at("22:00"),
        at("21:00"),
        fixed,
        0,
        minutes * 60,
        min * 60,
        new Charge(price, price, true),
        known,
        0,
        0,
        false);
  }

  static Leg leg(int mins, int fare) {
    return new Leg(
        "a",
        "b",
        fare > 0 ? "TRANSIT" : "WALK",
        mins * 60,
        fare > 0 ? 0 : mins * 60,
        0,
        Long.MAX_VALUE,
        new Charge(fare, (long) fare, false),
        true);
  }

  static Input sample(
      String meet,
      String dinner,
      String deadline,
      boolean indoor,
      boolean known,
      int min,
      boolean round,
      Long limit,
      Map<String, Long> paid) {
    return new Input(
        at("15:00"),
        at(meet),
        600,
        at(deadline),
        2,
        limit,
        true,
        900,
        List.of(
            v("coffee", 50, min, 0, 3000, true),
            v(indoor ? "gallery" : "photo", 40, min - 10, 0, indoor ? 1000 : 0, known),
            v("dinner", 60, 60, at(dinner), 7000, true)),
        List.of(
            round ? leg(30, 2000) : leg(0, 0),
            leg(10, 0),
            leg(10, 0),
            round ? leg(50, 2000) : leg(0, 0)),
        round,
        paid,
        0);
  }

  static Input normal() {
    return sample("15:40", "17:40", "20:00", false, true, 35, true, 30000L, Map.of());
  }

  @Test
  void saturday() {
    var r = solve(normal());
    assertThat(r.validation()).isEqualTo("PASS");
    assertThat(r.slots())
        .extracting(Slot::start)
        .containsExactly(at("15:50"), at("16:50"), at("17:40"));
    assertThat(r.slots())
        .extracting(Slot::end)
        .containsExactly(at("16:40"), at("17:30"), at("18:40"));
    assertThat(r.finish()).isEqualTo(at("19:30"));
    assertThat(r.upper()).isEqualTo(24000L);
    assertThat(r.slots().getLast().latestLeave()).isEqualTo(at("19:10"));
  }

  @Test
  void indoorAndMissingEntry() {
    for (boolean known : List.of(true, false)) {
      var r = solve(sample("15:40", "17:40", "20:00", true, known, 35, true, 30000L, Map.of()));
      assertThat(r.upper()).isEqualTo(26000L);
      assertThat(r.validation()).isEqualTo(known ? "PASS" : "UNKNOWN");
    }
  }

  @Test
  void delay() {
    var r = solve(sample("16:10", "17:40", "20:00", false, true, 35, true, 30000L, Map.of()));
    assertThat(r.slots())
        .extracting(Slot::start)
        .containsExactly(at("16:20"), at("17:05"), at("17:40"));
    assertThat(r.slots())
        .extracting(Slot::end)
        .containsExactly(at("16:55"), at("17:30"), at("18:40"));
    assertThat(
            solve(sample("16:10", "17:40", "20:00", false, true, 36, true, 30000L, Map.of()))
                .validation())
        .isEqualTo("FAIL");
  }

  @Test
  void lateDinnerAndBoundary() {
    var r = solve(sample("15:40", "18:30", "20:00", false, true, 35, true, 30000L, Map.of()));
    assertThat(r.finish()).isEqualTo(at("20:20"));
    assertThat(r.problems()).contains("到家超时 20 分钟");
    assertThat(
            solve(sample("15:40", "18:30", "20:20", false, true, 35, true, 30000L, Map.of()))
                .validation())
        .isEqualTo("PASS");
  }

  @Test
  void partialAndPrepaid() {
    var r =
        solve(
            sample(
                "15:40",
                "17:40",
                "20:00",
                false,
                true,
                35,
                false,
                30000L,
                Map.of("coffee", 6000L)));
    assertThat(r.finish()).isEqualTo(at("18:40"));
    assertThat(r.upper()).isEqualTo(20000L);
    assertThat(
            solve(sample("15:40", "17:40", "20:00", false, true, 35, true, 0L, Map.of()))
                .validation())
        .isEqualTo("FAIL");
  }

  @Test
  void unknownLastEntryLastBusAndTamperedResult() {
    var normal = normal();
    var slots = new ArrayList<>(solve(normal).slots());
    slots.set(2, new Slot(at("17:41"), at("18:41"), at("19:10")));
    assertThat(validate(normal, slots).validation()).isEqualTo("FAIL");
    var c = new Charge(0, null, false);
    for (int i = 0; i < 3; i++) {
      var stop =
          new Visit(
              "museum",
              0,
              at("22:00"),
              at(i == 0 ? "14:59" : "17:00"),
              0,
              0,
              1800,
              1200,
              c,
              true,
              0,
              0,
              false);
      var bus =
          new Leg(
              "museum",
              "home",
              "TRANSIT",
              2400,
              60,
              0,
              at(i == 1 ? "15:19" : "18:00"),
              new Charge(0, 0L, false),
              true);
      var r =
          solve(
              new Input(
                  at("15:00"),
                  0,
                  0,
                  at("20:00"),
                  1,
                  null,
                  true,
                  900,
                  List.of(stop),
                  List.of(leg(0, 0), bus),
                  true,
                  Map.of(),
                  0));
      assertThat(r.validation()).isEqualTo(i == 2 ? "UNKNOWN" : "FAIL");
      assertThat(r.upper()).isNull();
    }
  }
}
