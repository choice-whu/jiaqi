package me.choicelab.jiaqi;

import java.util.*;

// Times are epoch seconds. Every fare is for the whole party unless explicitly per person.
final class Solver {
  record Charge(long low, Long high, boolean perPerson) {
    long lower(int people) {
      return low * (perPerson ? people : 1);
    }

    Long upper(int people) {
      return high == null ? null : high * (perPerson ? people : 1);
    }
  }

  record Visit(
      String key,
      long open,
      long close,
      long lastEntry,
      long fixed,
      int queue,
      int preferred,
      int min,
      Charge cost,
      boolean verified,
      long arrived,
      long left,
      boolean skipped) {}

  record Leg(
      String from,
      String to,
      String mode,
      int seconds,
      int walk,
      int buffer,
      long lastDeparture,
      Charge fare,
      boolean verified) {}

  record Input(
      long depart,
      long meet,
      int buffer,
      long deadline,
      int party,
      Long budget,
      boolean transport,
      int walkLimit,
      List<Visit> visits,
      List<Leg> legs,
      boolean round,
      Map<String, Long> paid,
      long available) {}

  record Slot(long start, long end, long latestLeave) {}

  record Result(
      List<Slot> slots,
      long finish,
      long lower,
      Long upper,
      int walk,
      String validation,
      List<String> problems,
      List<String> unknowns) {}

  static List<Slot> forward(Input b, int[] durations) {
    long at = b.depart;
    List<Slot> slots = new ArrayList<>();
    for (int i = 0; i < b.visits.size(); i++) {
      Visit v = b.visits.get(i);
      Leg l = b.legs.get(i);
      if (v.arrived == 0 && !v.skipped) {
        at = Math.max(at, b.available) + l.seconds + l.buffer;
        if (b.visits.subList(0, i).stream().allMatch(Visit::skipped))
          at = Math.max(at, b.meet) + b.buffer;
        at = Math.max(at + v.queue, Math.max(v.open, v.fixed));
      } else if (v.arrived > 0) at = v.arrived;
      long start = at;
      if (v.left > 0) at = v.left;
      else if (!v.skipped) at = Math.max(at + durations[i], b.available);
      slots.add(new Slot(start, at, 0));
    }
    return slots;
  }

  // Share lost time across flexible visits before each binding deadline.
  static Result solve(Input b) {
    int n = b.visits.size();
    int[] d = b.visits.stream().mapToInt(Visit::preferred).toArray();
    if (n < 1 || n > 6 || b.legs.size() != n + 1) throw new IllegalArgumentException();
    for (int i = 0; i < n; i++) {
      Visit v = b.visits.get(i);
      if (v.skipped || v.left > 0) continue;
      var s = forward(b, d).get(i);
      long limit = v.fixed > 0 ? Math.min(v.fixed, v.lastEntry) : v.lastEntry;
      shrink(b, d, i - 1, s.start - limit);
      int next = i + 1;
      while (next < n && b.visits.get(next).skipped) next++;
      long endLimit = Math.min(v.close, b.legs.get(next).lastDeparture);
      if (next == n)
        endLimit = Math.min(endLimit, b.deadline - b.legs.get(n).seconds - b.legs.get(n).buffer);
      shrink(b, d, i, forward(b, d).get(i).end - endLimit);
    }
    var slots = forward(b, d);
    long next = b.deadline;
    for (int i = n - 1; i >= 0; i--) {
      var v = b.visits.get(i);
      var l = b.legs.get(i + 1);
      var s = slots.get(i);
      long latest = Math.min(l.lastDeparture, next - l.seconds - l.buffer);
      if (v.skipped) {
        slots.set(i, new Slot(s.start, s.end, latest));
        next = latest;
        continue;
      }
      latest = Math.min(v.close, latest);
      slots.set(i, new Slot(s.start, s.end, latest));
      next = Math.min(v.fixed > 0 ? v.fixed : v.lastEntry, latest - (s.end - s.start)) - v.queue;
    }
    return validate(b, slots);
  }

  static void shrink(Input b, int[] d, int last, long seconds) {
    if (seconds <= 0) return;
    var eligible = new ArrayList<Integer>();
    for (int i = last; i >= 0; i--) {
      var v = b.visits.get(i);
      if (v.left > 0 || v.arrived > 0) break;
      if (!v.skipped && v.fixed == 0 && d[i] > v.min) eligible.add(i);
      if (v.fixed > 0) break;
    }
    if (eligible.isEmpty()) return;
    while (seconds > 0 && !eligible.isEmpty()) {
      long share = Math.ceilDiv(seconds, eligible.size());
      for (int i : eligible) {
        int cut = (int) Math.min(Math.min(seconds, share), d[i] - b.visits.get(i).min);
        d[i] -= cut;
        seconds -= cut;
      }
      eligible.removeIf(i -> d[i] <= b.visits.get(i).min);
    }
  }

  // Replay independently of forward/shrink. Unknown fare is never converted to a free fare.
  static Result validate(Input b, List<Slot> slots) {
    List<String> fail = new ArrayList<>(), unknown = new ArrayList<>();
    long time = b.depart, low = 0, high = 0;
    int walk = 0;
    boolean missing = false;
    var ledger = new HashMap<>(b.paid);
    for (int i = 0; i <= b.visits.size(); i++) {
      Leg l = b.legs.get(i);
      Visit v = i < b.visits.size() ? b.visits.get(i) : null;
      boolean past = v != null && (v.arrived > 0 || v.skipped);
      if (!past) {
        time = Math.max(time, b.available);
        if (time > l.lastDeparture)
          fail.add("错过末班或最晚出发 " + Math.ceilDiv(time - l.lastDeparture, 60) + " 分钟");
        if (!l.verified) unknown.add(l.from + " → " + l.to + " 路线待核实");
        if (l.verified && l.walk > b.walkLimit)
          fail.add("单段步行超出 " + Math.ceilDiv(l.walk - b.walkLimit, 60) + " 分钟");
        time += l.seconds + l.buffer;
      }
      walk += l.walk;
      if (v != null && !v.skipped) {
        Slot s = slots.get(i);
        if (!past) {
          if (b.visits.subList(0, i).stream().allMatch(Visit::skipped))
            time = Math.max(time, b.meet) + b.buffer;
          if (s.start < Math.max(time + v.queue, v.open)) fail.add("到站或开放前开始");
          if (s.start > v.lastEntry)
            fail.add("超过最后入场 " + Math.ceilDiv(s.start - v.lastEntry, 60) + " 分钟");
          if (v.fixed > 0 && s.start != v.fixed)
            fail.add("预约冲突 " + Math.ceilDiv(Math.abs(s.start - v.fixed), 60) + " 分钟");
        }
        if (v.left == 0) {
          if (!v.verified) unknown.add(v.key + " 地点、开放、入场及价格待本人核实");
          if (s.end > v.close) fail.add("超过关门 " + Math.ceilDiv(s.end - v.close, 60) + " 分钟");
          if (s.end - s.start < v.min) fail.add("停留不足");
        }
        if (v.left > 0 && s.end != v.left || v.arrived > 0 && s.start != v.arrived)
          fail.add("实际记录冲突");
        time = s.end;
      }
      for (int k = 0; k < 2; k++) {
        if (k == 0 && !b.transport || k == 1 && (v == null || v.skipped)) continue;
        String key = k == 0 ? "leg:" + l.from + ":" + l.to : v.key;
        Charge c = k == 0 ? l.fare : v.cost;
        Long actual = ledger.remove(key);
        if (actual != null) {
          low += actual;
          high += actual;
        } else {
          low += c.lower(b.party);
          Long upper = c.upper(b.party);
          if (upper == null) missing = true;
          else high += upper;
        }
      }
    }
    for (var e : ledger.entrySet())
      if (b.transport || !e.getKey().startsWith("leg:")) {
        low += e.getValue();
        high += e.getValue();
      }
    if (time > b.deadline)
      fail.add((b.round ? "到家" : "活动结束") + "超时 " + Math.ceilDiv(time - b.deadline, 60) + " 分钟");
    if (missing) unknown.add("费用上界未知");
    if (b.budget != null) {
      if (low > b.budget) fail.add("最低费用超出 " + (low - b.budget) + " 分");
      else if (high > b.budget) unknown.add("费用上界超出预算");
    }
    return new Result(
        slots,
        time,
        low,
        missing ? null : high,
        walk,
        !fail.isEmpty() ? "FAIL" : !unknown.isEmpty() ? "UNKNOWN" : "PASS",
        fail,
        unknown);
  }
}
