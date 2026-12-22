package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Solver.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;

// At most seven arcs and two modes per arc. Search complete mode combinations on the shortlist.
final class Routing {
  static Input choose(ObjectNode x, Input base) {
    var choices = new ArrayList<List<Leg>>();
    for (var leg : base.legs()) {
      var options = new LinkedHashMap<String, Leg>();
      options.put(leg.mode(), leg);
      if (!leg.mode().equals("NONE") && !x.path("actual").has(leg.to())) {
        for (var d : x.path("matrix").path(leg.from() + ":" + leg.to())) {
          int duration = d.path("seconds").asInt();
          String mode = d.path("mode").asText();
          boolean transit = "TRANSIT".equals(mode);
          if (!transit && !"WALK".equals(mode) || duration <= 0) continue;
          long fare = d.path("fare").asLong();
          if (transit && d.path("departure").asLong() < base.depart() - 900) continue;
          options.putIfAbsent(
              mode,
              new Leg(
                  leg.from(),
                  leg.to(),
                  mode,
                  duration,
                  d.path("walk").asInt(),
                  0,
                  d.path("lastDeparture").asLong(Long.MAX_VALUE),
                  new Charge(fare, fare, false),
                  !transit && !d.path("walkEstimated").asBoolean()));
        }
      }
      choices.add(options.values().stream().limit(2).toList());
    }
    int count = choices.stream().mapToInt(List::size).reduce(1, (a, b) -> a * b);
    if (count == 1) return base;
    long bestScore = Long.MAX_VALUE;
    Input best = base;
    for (int index = 0; index < count; index++) {
      int current = index;
      var legs = new ArrayList<Leg>();
      for (var options : choices) {
        legs.add(options.get(current % options.size()));
        current /= options.size();
      }
      Input trial =
          new Input(
              base.depart(),
              base.meet(),
              base.buffer(),
              base.deadline(),
              base.party(),
              base.budget(),
              base.transport(),
              base.walkLimit(),
              base.visits(),
              legs,
              base.round(),
              base.paid(),
              base.available());
      var r = Solver.solve(trial);
      if (!r.problems().isEmpty()) continue;
      boolean stale = false;
      for (int i = 0; i < legs.size(); i++) {
        var leg = legs.get(i);
        if (!leg.mode().equals("TRANSIT") || x.path("actual").has(leg.to())) continue;
        long departure =
            Math.max(base.available(), i == 0 ? base.depart() : r.slots().get(i - 1).end());
        boolean match = false;
        for (var d : x.path("matrix").path(leg.from() + ":" + leg.to()))
          if (d.path("mode").asText().equals("TRANSIT")
              && d.path("seconds").asInt() == leg.seconds()
              && Math.abs(departure - d.path("departure").asLong()) <= 900) match = true;
        stale |= !match;
      }
      if (stale) continue;
      long score =
          r.finish()
              - base.depart()
              + r.walk() * ("少走路".equals(x.path("strategy").asText()) ? 4L : 1L)
              + r.lower() / ("低费用".equals(x.path("strategy").asText()) ? 1 : 10)
              + r.unknowns().size() * 600L;
      if (score < bestScore) {
        bestScore = score;
        best = trial;
      }
    }
    return best;
  }
}
