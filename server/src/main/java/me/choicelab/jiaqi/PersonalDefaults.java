package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.*;

final class PersonalDefaults {
  static final Set<String> TAGS =
      Set.of("defaultBudget", "defaultWalk", "defaultIndoor", "defaultModes", "defaultCount");

  static int number(String content) {
    var m = Pattern.compile("[0-9]{1,7}").matcher(content);
    return m.find() ? Integer.parseInt(m.group()) : -1;
  }

  static boolean valid(String tag, String content) {
    int n = number(content);
    return switch (tag) {
      case "defaultBudget" -> n >= 0 && content.equals("总预算" + n + "元");
      case "defaultWalk" -> n >= 0 && n <= 720 && content.equals("单段步行上限" + n + "分钟");
      case "defaultIndoor" -> content.equals("只选室内");
      case "defaultModes" -> Set.of("只步行", "步行和公交").contains(content);
      case "defaultCount" -> n >= 1 && n <= 6 && content.equals("安排" + n + "站");
      default -> true;
    };
  }

  static void apply(ObjectNode x, List<ObjectNode> rows) {
    ObjectNode b = brief(x);
    var used = x.putArray("memoryDefaults");
    for (var r : rows) {
      String tag = r.path("tag").asText(), c = r.path("content").asText();
      if (!TAGS.contains(tag) || !valid(tag, c) || r.hasNonNull("sourceId")) continue;
      int n = number(c);
      switch (tag) {
        case "defaultBudget" -> {
          if (b.at("/budget/unlimited").asBoolean() || b.at("/budget/amountFen").isIntegralNumber())
            continue;
          b.withObject("/budget").put("amountFen", n * 100L);
        }
        case "defaultWalk" -> {
          if (b.has("maxWalkMinutesPerLeg")
              || b.path("note").asText().matches("(?s).*(单段|每段).*分钟.*")) continue;
          b.put("maxWalkMinutesPerLeg", n);
        }
        case "defaultIndoor" -> {
          if (b.has("indoor") || b.path("note").asText().contains("户外")) continue;
          b.put("indoor", true);
        }
        case "defaultModes" -> {
          if (b.has("modes")) continue;
          var modes = b.putArray("modes").add("WALK");
          if (c.equals("步行和公交")) modes.add("TRANSIT");
        }
        case "defaultCount" -> {
          if (b.has("count") || x.has("previous")) continue;
          b.put("count", n);
        }
        default -> {
          continue;
        }
      }
      used.add(c);
    }
  }
}
