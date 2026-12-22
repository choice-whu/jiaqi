"use strict";
const $ = (s) => document.querySelector(s),
  form = $("#create"),
  content = $("#content"),
  notice = $("#notice"),
  f = form.elements;
const state = {
  PLANNED: "已采纳",
  DRAFT: "待选",
  IN_PROGRESS: "进行中",
  CANCELLED: "已取消",
  PARTIAL: "部分完成",
  COMPLETED: "已完成",
  ARCHIVED: "旧版参考",
};
let epoch = 0;
const id = () => crypto.randomUUID();
function el(parent, tag, value) {
  const e = document.createElement(tag);
  if (value != null) e.textContent = value;
  parent.append(e);
  return e;
}
function report(error) {
  notice.textContent = error.message || "连接中断，请刷新";
}
function button(node, label, fn) {
  const b = el(node, "button", label);
  b.type = "button";
  b.onclick = async () => {
    b.disabled = true;
    try {
      await fn();
    } catch (e) {
      report(e);
    } finally {
      b.disabled = false;
    }
  };
  return b;
}
async function api(path, body, revision, method = body ? "POST" : "GET") {
  const headers = { "X-Jiaqi": "1" };
  const init = { method, headers };
  if (body) {
    headers["Content-Type"] = "application/json";
    headers["Idempotency-Key"] = id();
    if (revision) headers["If-Match"] = '"' + revision + '"';
    init.body = JSON.stringify(body);
  }
  let r;
  try {
    r = await fetch("/api/v2/" + path, init);
  } catch {
    r = await fetch("/api/v2/" + path, init);
  }
  const result = await r.json().catch(() => ({}));
  if (!r.ok) throw Error(result.message || "请求失败 " + r.status);
  return result;
}
const time = (t) => t.slice(11, 16),
  yuan = (v) => (v == null ? "待核实" : "¥" + v / 100);
function input(parent, label) {
  const node = el(el(parent, "label", label), "input");
  node.type = "number";
  node.required = true;
  node.min = "0";
  node.step = ".01";
  return node;
}
function showPlan(o, p, active) {
  const wrap = el(content, "article"),
    path = "outings/" + o.id + "/";
  el(wrap, "h2", (active ? "当前安排" : "待选") + " v" + p.version);
  el(
    wrap,
    "p",
    (p.scope === "ROUND_TRIP" ? "往返" : "仅活动，不含往返") +
      " · " +
      yuan(p.costFen.lower) +
      (p.costFen.upper == null ? " 起，费用上限未知" : "") +
      " · 步行约 " +
      (p.walkMinutes ?? "待查") +
      " 分钟",
  );
  el(wrap, "p", p.weather + " · " + p.observedAt.slice(0, 16));
  for (const impact of p.impacts || []) el(wrap, "p", impact);
  for (const s of p.stops) {
    for (const fact of s.evidence || []) {
      if (!fact.sourceRef?.startsWith("https://")) continue;
      const a = el(wrap, "a", s.name + (fact.conflict ? " · 来源冲突" : fact.sourceType === "BRAVE_LOCAL" ? " · Brave 门店资料，待核实" : " · 官网依据") + " ↗");
      a.href = fact.sourceRef;
      a.target = "_blank";
      a.rel = "noreferrer noopener";
    }
    el(wrap, "strong", time(s.start) + "–" + time(s.end) + "　" + s.name);
    el(
      wrap,
      "p",
      s.address +
        " · " +
        s.source +
        " · " +
        yuan(s.costFen) +
        " · 最晚 " +
        (s.latestLeave ? time(s.latestLeave) : "待核实") +
        " 离开",
    );
  }
  for (const l of p.legs)
    el(
      wrap,
      "p",
      l.from +
        " → " +
        l.to +
        "　" +
        l.source +
        " " +
        (l.seconds ? Math.ceil(l.seconds / 60) + " 分钟" : ""),
    );
  for (const d of p.diff) el(wrap, "small", d);
  if (active) return;
  if (p.validation === "PASS") {
    button(wrap, "采纳这个版本", async () => {
      await api(path + "adopt", { planId: p.planId }, o.revision);
      await route();
    });
    return;
  }
  const check = el(wrap, "form");
  el(check, "h3", "待本人核实");
  const costs = p.stops.filter(s=>!s.completed&&!s.skipped).map((s) => [
    s.stopKey,
    input(check, s.name + "（元）"),
  ]);
  const legs = p.legs.filter(l=>!l.past).map((l) => {
    const v = input(check, l.from + " 到 " + l.to + " 步行分钟");
    v.step = "1";
    v.min = "1";
    return v;
  });
  const label = el(
    check,
    "label",
    "我已核实具体地点、时段、入场、费用与步行路线",
  );
  label.className = "wide";
  const box = el(label, "input");
  box.type = "checkbox";
  box.required = true;
  label.prepend(box);
  const send = el(check, "button", "按核实结果重算");
  send.className = "wide";
  check.onsubmit = async (e) => {
    e.preventDefault();
    send.disabled = true;
    try {
      await api(
        path + "verify",
        {
          planId: p.planId,
          confirmed: true,
          costs: Object.fromEntries(
            costs.map(([k, v]) => [k, Math.round(100 * v.value)]),
          ),
          legs: legs.map((v) => ({ mode: "WALK", minutes: +v.value })),
        },
        o.revision,
      );
      await route();
    } catch (e) {
      report(e);
    } finally {
      send.disabled = false;
    }
  };
}
async function detail(key, token) {
  const path = "outings/" + key,
    o = await api(path);
  if (epoch !== token) return;
  el(content, "h2", o.brief.area + " · " + state[o.state]);
  el(
    content,
    "p",
    o.brief.departAt.slice(0, 10) +
      "　" +
      time(o.brief.departAt) +
      " 至 " +
      time(o.brief.latestArrival),
  );
  const job = o.job;
  for (const warning of job?.result?.warnings || []) el(content, "p", warning);
  if (["QUEUED", "RUNNING"].includes(job?.state)) {
    notice.textContent = "正在核对路线和时间…";
    setTimeout(() => {
      if (epoch === token) route();
    }, 1300);
  }
  for (const m of job?.result?.issues || []) el(content, "p", m);
  if (job?.state === "FAILED" && !job.result?.issues?.length) el(content, "p", job.result?.message || "任务未完成，请重新规划");
  if (o.active) showPlan(o, o.active, true);
  const act = async (action, stopKey) => {
    await api(
      path + "/events",
      {
        eventId: id(),
        planId: o.activePlanId,
        action,
        stopKey,
        actualAt: new Date().toISOString(),
      },
      o.revision,
    );
    await route();
  };
  if (o.actions.includes("START"))
    button(content, "开始出行", () => act("START"));
  if (o.state === "IN_PROGRESS") {
    const next = o.active.stops.find(
      (s) =>
        !o.events.some(
          (e) =>
            s.stopKey === e.stopKey && ["LEFT", "SKIPPED"].includes(e.action),
        ),
    );
    if (next) {
      const here = o.events.some(
        (e) => e.stopKey === next.stopKey && e.action === "ARRIVED",
      );
      button(content, (here ? "离开" : "到达") + next.name, () =>
        act(here ? "LEFT" : "ARRIVED", next.stopKey),
      );
      if (!here) button(content, "跳过", () => act("SKIPPED", next.stopKey));
    } else button(content, "完成行程", () => act("COMPLETED"));
    button(content, "部分完成", () => act("PARTIAL"));
  }
  if (o.actions.includes("FEEDBACK"))
    for (let i = 1; i <= 5; i++)
      button(content, i + " 分", async () => {
        await api(path + "/feedback", { rating: i }, o.revision);
        notice.textContent = "已记录评价";
      });
  if (job?.state === "SUCCEEDED" && o.actions.includes("PLAN")) {
    const ids = (job.result.candidates || []).map((c) => c.planId);
    const versions = o.versions.slice(0, 4);
    const rank = (v) => (v.validation === "PASS" ? -1 : ids.indexOf(v.id));
    for (const v of versions.sort((a, b) => rank(a) - rank(b))) {
      if (v.state !== "PROPOSED" || v.jobId !== job.id) continue;
      if (v.validation !== "PASS" && !ids.includes(v.id)) continue;
      const p = await api(path + "/plans/" + v.id);
      if (token !== epoch) return;
      showPlan(o, p, false);
    }
  }
  button(content, "删除行程", async () => {
    if (confirm("删除这次行程及所有版本？")) {
      await api(path, {}, o.revision, "DELETE");
      location.hash = "history";
    }
  });
}
async function route() {
  const token = ++epoch;
  content.replaceChildren();
  notice.textContent = "";
  form.hidden = true;
  const page = location.hash.slice(1);
  try {
    if (page === "history") {
      el(content, "h2", "我的行程");
      const list = await api("outings");
      if (epoch !== token) return;
      if (!list.items.length) el(content, "p", "暂无行程");
      for (const o of list.items)
        button(
          content,
          (o.departAt || "").slice(0, 10) +
            " " +
            o.area +
            " · " +
            state[o.state],
          () => (location.hash = "trip/" + o.id),
        );
    } else if (/^trip\/[a-f0-9-]{36}$/.test(page))
      await detail(page.slice(5), token);
    else form.hidden = false;
  } catch (e) {
    report(e);
  }
}
form.onsubmit = async (e) => {
  e.preventDefault();
  const btn = form.querySelector("button");
  btn.disabled = true;
  try {
    const brief = {
      area: f.area.value,
      city: "武汉",
      zone: "Asia/Shanghai",
      partySize: +f.party.value,
      count: +f.count.value,
      scope: f.round.checked ? "ROUND_TRIP" : "ACTIVITY_ONLY",
      note: f.note.value,
      indoor: f.indoor.checked,
      modes: ["WALK"],
      maxWalkMinutesPerLeg: +f.walk.value,
      budget: {
        includeTransport: true,
        ...(f.budget.value
          ? { amountFen: Math.round(100 * f.budget.value) }
          : { unlimited: true }),
      },
      departAt: f.day.value + "T" + f.start.value + ":00+08:00",
      latestArrival: f.day.value + "T" + f.end.value + ":00+08:00",
    };
    if (f.round.checked) {
      brief.origin = { placeRef: f.origin.value };
      brief.returnTo = { placeRef: f.returnTo.value };
    }
    const permissions = Object.fromEntries(
      ["map", "web", "model", "weather"].map((k) => [k, !!f[k]?.checked]),
    );
    const o = await api("outings", { submit: true, brief, permissions });
    location.hash = "trip/" + o.outingId;
  } catch (e) {
    report(e);
  } finally {
    btn.disabled = false;
  }
};
f.round.onchange = () => {
  for (const k of ["origin", "returnTo"]) {
    f[k].required = f.round.checked;
    f[k].parentElement.hidden = !f.round.checked;
  }
};
api("config")
  .then((c) => {
    if (c.apiVersion !== 2) throw Error("请先升级行程服务");
    c.areas.forEach((a) => el(f.area, "option", a));
    f.area.value = "江汉路";
    const day = (i) =>
      new Date(Date.parse(c.serverTime) + 28800000 + i * 86400000)
        .toISOString()
        .slice(0, 10);
    f.day.min = day(0);
    f.day.value = day(1);
    f.day.max = day(14);
    for (const [k, label] of Object.entries({
      model: "DeepSeek 选择查询工具",
      map: c.mapProvider === "OSM" ? "OpenStreetMap 步行查询" : "高德查询",
      weather: "查询天气",
      web: "Brave 全网搜索与营业核查",
    })) {
      if (!c.providers[k]) {
        if (k !== "weather") el($("#access"), "p", label + "未配置，无法规划");
        continue;
      }
      const l = el($("#access"), "label", label),
        box = el(l, "input");
      box.type = "checkbox";
      box.name = k;
      box.required = k !== "weather";
      l.prepend(box);
    }
    window.addEventListener("hashchange", route);
    route();
  })
  .catch(report);
