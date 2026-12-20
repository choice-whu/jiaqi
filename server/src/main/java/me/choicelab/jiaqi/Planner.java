package me.choicelab.jiaqi;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static me.choicelab.jiaqi.Catalog.*;

import com.alibaba.cloud.ai.graph.*;
import com.alibaba.cloud.ai.graph.state.strategy.ReplaceStrategy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;

@Service
class Planner {
  static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

  record Brief(
      String area,
      LocalDate date,
      int start,
      int end,
      int budget,
      String me,
      String partner,
      String avoid,
      String note,
      boolean indoor,
      boolean nearby,
      boolean online,
      boolean ai,
      boolean web) {
    void validate() {
      LocalDate today = LocalDate.now(ZONE);
      if (date == null
          || date.isBefore(today)
          || date.isAfter(today.plusDays(14))
          || (date.equals(today) && start < LocalTime.now(ZONE).toSecondOfDay() / 60))
        throw new IllegalArgumentException("请选未来 14 天内还没开始的时段。");
      if (start < 480
          || end > 1320
          || end - start < 60
          || end - start > 360
          || budget < 0
          || budget > 5000)
        throw new IllegalArgumentException("请安排 08:00 至 22:00 之间的 1–6 小时，双人预算 0–5000 元。");
      if (ALL.stream().noneMatch(p -> p.area().equals(area)) || note == null || note.length() > 240)
        throw new IllegalArgumentException("请检查片区或备注长度。");
      for (String t : new String[] {me, partner, avoid})
        if (t == null || (!t.isBlank() && !TYPES.contains(t)))
          throw new IllegalArgumentException("请选择有效的偏好。");
    }
  }

  record Request(
      Brief brief,
      List<String> keep,
      List<String> skip,
      List<String> liked,
      List<String> disliked,
      Map<String, String> locked) {
    Request(
        Brief brief,
        List<String> keep,
        List<String> skip,
        List<String> liked,
        List<String> disliked) {
      this(brief, keep, skip, liked, disliked, Map.of());
    }
  }

  record Stop(
      String id,
      String name,
      String type,
      boolean indoor,
      int cost,
      int start,
      int end,
      int walk,
      boolean measured,
      String idea) {}

  record Alternative(String area, int start, int end, int budget) {}

  record Plan(
      String area,
      LocalDate date,
      int cost,
      int budget,
      List<Stop> stops,
      List<String> checks,
      String tip,
      List<Tools.Link> links,
      int rounds,
      List<Alternative> alternatives,
      Map<String, Position> positions) {}

  record Position(double lng, double lat, boolean estimated) {}

  // Only the selected public destinations are exposed on the owner's plan.
  private static Map<String, Position> positions(State state) {
    Map<String, Position> result = new HashMap<>();
    for (var stop : state.stops) {
      var point = state.points.get(stop.id());
      var anchor = find(stop.id());
      result.put(
          stop.id(),
          point == null
              ? new Position(anchor.lng(), anchor.lat(), true)
              : new Position(point.lng(), point.lat(), false));
    }
    return result;
  }

  static class State {
    public Request req;
    public String runId;
    public boolean indoor, nearby, search, valid, model;
    public Map<String, String> actual = new HashMap<>();
    public List<String> tags = new ArrayList<>(),
        checks = new ArrayList<>(),
        route = new ArrayList<>();
    public List<Stop> stops = new ArrayList<>();
    public List<Tools.Link> links = new ArrayList<>();
    public Map<String, Integer> walks = new HashMap<>();
    public Map<String, Tools.Point> points = new HashMap<>();
    public Set<String> missing = new HashSet<>();
    public List<Alternative> alternatives = new ArrayList<>();
    public String tip = "";
    public int rounds;

    Brief brief() {
      return req.brief();
    }
  }

  private final Tools tools;
  private final Map<String, String> stages = new java.util.concurrent.ConcurrentHashMap<>();

  String stage(String id) {
    return stages.get(id);
  }

  private final ObjectMapper json;
  private final CompiledGraph graph;

  Planner(Tools tools, ObjectMapper json) throws Exception {
    this.tools = tools;
    this.json = json;
    graph =
        new StateGraph(() -> Map.of("data", new ReplaceStrategy()))
            .addNode("understand", node_async(s -> step(s, "understand", this::understand)))
            .addNode("weather", node_async(s -> step(s, "weather", this::weather)))
            .addNode("propose", node_async(s -> step(s, "propose", this::propose)))
            .addNode("verify", node_async(s -> step(s, "verify", this::verify)))
            .addNode("sources", node_async(s -> step(s, "sources", this::sources)))
            .addEdge(StateGraph.START, "understand")
            .addEdge("understand", "weather")
            .addEdge("weather", "propose")
            .addEdge("propose", "verify")
            .addConditionalEdges(
                "verify",
                edge_async(
                    s -> {
                      var x = read(s);
                      return !x.valid && !x.route.isEmpty() && x.rounds < 3 ? "retry" : "finish";
                    }),
                Map.of("retry", "propose", "finish", "sources"))
            .addEdge("sources", StateGraph.END)
            .compile();
  }

  private State read(OverAllState s) throws Exception {
    return json.readValue(s.value("data", String.class).orElseThrow(), State.class);
  }

  private Map<String, Object> step(OverAllState state, String stage, Consumer<State> action)
      throws Exception {
    var x = read(state);
    if (x.runId != null) stages.put(x.runId, stage);
    action.accept(x);
    return Map.of("data", json.writeValueAsString(x));
  }

  Plan run(Request req) throws Exception {
    return run(req, null);
  }

  Plan run(Request req, String runId) throws Exception {
    try {
      return execute(req, runId);
    } finally {
      if (runId != null) stages.remove(runId);
    }
  }

  private Plan execute(Request req, String runId) throws Exception {
    var start = new State();
    start.runId = runId;
    start.req = req;
    if (req.locked != null) start.actual.putAll(req.locked);
    var x = read(graph.invoke(Map.of("data", json.writeValueAsString(start))).orElseThrow());
    var b = req.brief;
    return new Plan(
        b.area,
        b.date,
        x.stops.stream().mapToInt(Stop::cost).sum(),
        b.budget,
        x.stops,
        x.checks,
        x.tip,
        x.links,
        x.rounds,
        x.alternatives,
        positions(x));
  }

  private void understand(State x) {
    var b = x.brief();
    x.indoor = b.indoor;
    x.nearby = b.nearby;
    x.search = b.web;
    String note = b.note;
    if (b.ai && !note.isBlank() && tools.capabilities().get("model")) {
      try {
        var i = tools.interpret(note);
        x.tags.addAll(i.interests());
        x.model = true;
        x.indoor |= i.indoor();
        x.nearby |= i.nearby();
        if (i.search() && !b.web) x.checks.add("心愿涉及实时信息，可在联网选项启用网页检索。");
        x.checks.add("模型已提取偏好，地点和时间由规划器校验。");
      } catch (Exception e) {
        x.checks.add("模型暂不可用，已改用关键词。");
      }
    }
    if (!note.isBlank() && x.checks.isEmpty()) x.checks.add("按关键词理解备注，时间、预算和排除项以表单为准。");
    for (String t : TYPES)
      if (note.contains(t) && !note.matches(".*(不|别|拒绝).{0,3}" + t + ".*") && !x.tags.contains(t))
        x.tags.add(t);
    if (note.matches(".*(吃饭|晚餐|午餐|吃点).*")) x.tags.add("美食");
    x.indoor |= note.matches(".*(怕晒|只想室内|避雨|不要户外|只去室内).*");
    x.nearby |= note.matches(".*(少走|不想走|脚疼|走不动).*");
    x.tags.removeIf(t -> t.equals(b.avoid));
  }

  private void weather(State x) {
    var b = x.brief();
    if (!b.online || !tools.capabilities().get("weather")) {
      x.checks.add("未查询天气，出发前请查看预报。");
      return;
    }
    try {
      int rain = tools.rain(b.date);
      x.indoor |= rain >= 60;
      x.checks.add("武汉当日最高降水概率 " + rain + "%（Open-Meteo）" + (rain >= 60 ? "，已筛选室内活动。" : "。"));
    } catch (Exception e) {
      x.checks.add("暂时查不到当日天气，雨天可勾选室内活动。");
    }
  }

  private static int walk(State x, Place a, Place b) {
    return x.walks.getOrDefault(a.id() + b.id(), (int) Math.ceil(a.distance(b) / 65.0));
  }

  // Leave time to find entrances, cross streets or wait for a seat.
  private List<Stop> schedule(State x, List<Place> route) {
    var b = x.brief();
    int time = b.start, cost = 0;
    var stops = new ArrayList<Stop>();
    Place prev = null;
    for (var p : route) {
      int w = prev == null ? 0 : walk(x, prev, p);
      if (w > (x.nearby ? 12 : 32)) return List.of();
      if (prev != null) time += w + 10;
      cost += p.cost();
      int finish = time + p.minutes();
      if (time < p.open() * 60 || finish > p.close() * 60 || finish > b.end || cost > b.budget)
        return List.of();
      stops.add(
          new Stop(
              p.id(),
              x.actual.getOrDefault(p.id(), p.name()),
              p.type(),
              p.indoor(),
              p.cost(),
              time,
              finish,
              w,
              prev != null && x.walks.containsKey(prev.id() + p.id()),
              p.idea()));
      prev = p;
      time = finish;
    }
    return stops;
  }

  private double score(State x, List<Stop> route) {
    var b = x.brief();
    var types = new HashSet<String>();
    double score = 0;
    for (var p : route) {
      if (types.add(p.type)) {
        score += 20;
        if (b.me.equals(p.type)) score += 50;
        if (b.partner.equals(p.type)) score += 50;
        if (x.tags.contains(p.type)) score += 30;
        if (x.req.liked.contains(p.type)) score += 9;
        if (x.req.disliked.contains(p.type)) score -= 12;
      } else score -= 24;
      score -= p.walk * (x.nearby ? 2 : 0.65) + p.cost * 0.035;
      if (p.type.equals("美食")
          && ((p.start >= 690 && p.start < 810) || (p.start >= 1050 && p.start < 1200)))
        score += 12;
      if (p.type.equals("拍照") && p.start >= 960 && p.start < 1110) score += 5;
    }
    // Reward an explicitly ordered pair, e.g. 先喝咖啡再散步.
    if (b.note.contains("先") && b.note.contains("再")) {
      int split = b.note.indexOf("再");
      int first = -1, last = -1;
      for (int i = 0; i < route.size(); i++) {
        int at = b.note.indexOf(route.get(i).type);
        if (at >= 0 && at < split) first = i;
        if (at > split) last = i;
      }
      if (first >= 0 && last >= 0) score += first < last ? 20 : -20;
    }
    return score;
  }

  private void propose(State x) {
    var b = x.brief();
    x.rounds++;
    x.route.clear();
    var choices =
        ALL.stream()
            .filter(
                p ->
                    p.area().equals(b.area)
                        && (!x.indoor || p.indoor())
                        && !b.avoid.equals(p.type())
                        && !x.req.skip.contains(p.id())
                        && !(p.type().equals("看展") && b.date.getDayOfWeek() == DayOfWeek.MONDAY))
            .toList();
    record Candidate(double score, List<Stop> stops) {}
    var ranked = new ArrayList<Candidate>();
    for (var a : choices)
      for (var c : choices)
        if (a != c) {
          var candidates = new ArrayList<List<Place>>();
          candidates.add(List.of(a, c));
          if (x.req.keep.isEmpty() || x.req.keep.size() == 2)
            for (var d : choices) if (d != a && d != c) candidates.add(List.of(a, c, d));
          for (var r : candidates) {
            var ids = r.stream().map(Place::id).toList();
            if (!ids.stream().filter(x.req.keep::contains).toList().equals(x.req.keep)
                || (!x.req.keep.isEmpty() && ids.size() != x.req.keep.size() + 1)) continue;
            var stops = schedule(x, r);
            if (stops.isEmpty()) continue;
            ranked.add(new Candidate(score(x, stops), stops));
          }
        }
    if (ranked.isEmpty()) return;
    ranked.sort(Comparator.comparingDouble(Candidate::score).reversed());
    var options =
        ranked.stream()
            .filter(c -> c.score >= ranked.getFirst().score - 12)
            .limit(4)
            .map(Candidate::stops)
            .toList();
    int choice = 0;
    if (x.model && options.size() > 1 && x.rounds == 1) {
      try {
        choice = tools.choose(b.note, options);
        x.checks.add("模型在 " + options.size() + " 套合规候选中完成比选。");
      } catch (Exception e) {
        x.checks.add("模型比选失败，采用本地匹配度最高的方案。");
      }
    }
    for (var s : options.get(choice)) x.route.add(s.id());
  }

  private Tools.Point point(State x, Place place) throws Exception {
    String id = place.id();
    if (x.missing.contains(id)) throw new IllegalStateException();
    if (!x.points.containsKey(id)) {
      try {
        if (x.actual.containsKey(id)) {
          x.points.put(id, tools.locate(place, x.actual.get(id)));
        } else if (Set.of("咖啡", "美食", "书店").contains(place.type())) {
          var item = tools.nearby(place);
          if (x.actual.containsValue(item.name())) throw new IllegalStateException();
          x.actual.put(id, item.name());
          x.points.put(id, item.point());
        } else x.points.put(id, tools.locate(place, place.name()));
      } catch (Exception e) {
        x.missing.add(id);
        throw e;
      }
    }
    return x.points.get(id);
  }

  private void verify(State x) {
    if (x.route.isEmpty()) return;
    var r = x.route.stream().map(Catalog::find).toList();
    if (x.brief().online && tools.capabilities().get("map")) {
      for (int i = 1; i < r.size(); i++) {
        var a = r.get(i - 1);
        var b = r.get(i);
        String key = a.id() + b.id();
        if (x.walks.containsKey(key)) continue;
        try {
          x.walks.put(key, tools.walk(point(x, a), point(x, b)));
        } catch (Exception ignored) {
          /* A missing leg remains visibly estimated. */
        }
      }
    }
    x.stops = schedule(x, r);
    x.valid = !x.stops.isEmpty();
    if (!x.valid) x.checks.add("步行时间超过限制，已放弃第 " + x.rounds + " 套走法。");
  }

  // Dry run locally. Never send additional requests or change the original brief.
  private boolean feasible(State x, Alternative a) {
    var b = x.brief();
    var adjusted =
        new Brief(
            a.area, b.date, a.start, a.end, a.budget, b.me, b.partner, b.avoid, b.note, b.indoor,
            b.nearby, b.online, b.ai, b.web);
    try {
      adjusted.validate();
    } catch (IllegalArgumentException e) {
      return false;
    }
    var trial = new State();
    trial.req = new Request(adjusted, List.of(), List.of(), x.req.liked, x.req.disliked);
    trial.walks.putAll(x.walks);
    trial.indoor = x.indoor;
    trial.nearby = x.nearby;
    trial.tags.addAll(x.tags);
    propose(trial);
    if (trial.route.isEmpty()) return false;
    x.alternatives.add(a);
    return true;
  }

  private void alternatives(State x) {
    var b = x.brief();
    // Offer one change at a time, without dropping exclusions or changing date.
    for (int extra = 15; extra <= 180; extra += 15) {
      if (feasible(x, new Alternative(b.area, b.start, b.end + extra, b.budget))) break;
    }
    for (int amount = (b.budget / 5 + 1) * 5; amount <= 200; amount += 5) {
      if (feasible(x, new Alternative(b.area, b.start, b.end, amount))) break;
    }
    for (var area : ALL.stream().map(Place::area).distinct().toList()) {
      if (!area.equals(b.area) && feasible(x, new Alternative(area, b.start, b.end, b.budget)))
        break;
    }
  }

  private void sources(State x) {
    var b = x.brief();
    if (!x.valid) {
      if (!x.req.keep.isEmpty()) {
        x.tip = "保留其他站时没有合适的替代项。原方案还在，可以调整条件重新规划。";
        return;
      }
      alternatives(x);
      x.tip =
          "当前条件下排不出两站。"
              + (b.date.getDayOfWeek() == DayOfWeek.MONDAY ? "周一已避开可能闭馆的展馆。" : "")
              + (x.alternatives.isEmpty() ? "试试另一个日期或更长的时段。" : "按地点库估算，以下任一调整都可以排出行程。选择后重新核验。");
      return;
    }
    var types = x.stops.stream().map(Stop::type).toList();
    for (var t : List.of(b.me, b.partner))
      if (!t.isBlank() && !types.contains(t) && !x.checks.contains("本次未能安排" + t + "。"))
        x.checks.add("本次未能安排" + t + "。");
    if (!x.tags.isEmpty()) x.checks.add("从备注识别到 " + String.join("、", new TreeSet<>(x.tags)) + "。");
    var found =
        x.stops.stream()
            .filter(s -> x.actual.containsKey(s.id) && !x.req.keep.contains(s.id))
            .map(Stop::name)
            .toList();
    if (!found.isEmpty()) x.checks.add("高德周边检索推荐 " + String.join("、", found) + "。人均价格和营业状态待确认。");
    var matched = new ArrayList<String>();
    if (types.contains(b.me)) matched.add("你的" + b.me);
    if (types.contains(b.partner)) matched.add("对方的" + b.partner);
    if (!matched.isEmpty()) x.checks.add("已安排" + String.join("和", matched) + "。");
    int used = x.stops.getLast().end - b.start;
    x.checks.add("共 " + used + " 分钟，距离最晚结束还留有 " + (b.end - b.start - used) + " 分钟。");
    if (!x.req.keep.isEmpty()) x.checks.add("已保留其余地点和相对顺序，重新计算停留时间。");
    if (x.indoor) x.checks.add("只选室内活动，转场仍可能经过室外。");
    if (x.nearby) x.checks.add("每段步行按 12 分钟以内安排。");
    if (x.stops.stream().anyMatch(s -> s.walk > 0 && !s.measured))
      x.checks.add("部分步行按片区距离估算，实际入口和绕行可能影响用时。");
    if (x.search && b.online && tools.capabilities().get("web")) {
      var target =
          x.stops.stream().filter(s -> s.type.equals("看展")).findFirst().orElse(x.stops.getFirst());
      try {
        x.links = tools.search(target.name, target.type, b.date);
      } catch (Exception ignored) {
      }
      x.checks.add(
          x.links.isEmpty() ? "未获得有效的网页结果。" : "已检索「" + target.name + "」，网页仅供核对，未确认预约或营业状态。");
    } else x.checks.add("未检索网页。请自行确认营业和预约。");
  }
}
