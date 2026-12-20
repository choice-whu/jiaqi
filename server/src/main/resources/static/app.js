"use strict";
const $ = (id) => document.getElementById(id);
const esc = (s) =>
  String(s).replace(
    /[&<>"']/g,
    (c) =>
      ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[
        c
      ],
  );
const clock = (n) =>
  String(Math.floor(n / 60)).padStart(2, "0") +
  ":" +
  String(n % 60).padStart(2, "0");
const minutes = (s) => Number(s.slice(0, 2)) * 60 + Number(s.slice(3));
const day = (n) =>
  new Date(Date.now() + (8 + 24 * n) * 3600000).toISOString().slice(0, 10);
const uid = () =>
  "10000000-1000-4000-8000-100000000000".replace(/[018]/g, (c) =>
    (
      Number(c) ^
      (crypto.getRandomValues(new Uint8Array(1))[0] & (15 >> (Number(c) / 4)))
    ).toString(16),
  );
const external = (url, label) =>
  `<a rel="noopener noreferrer" target="_blank" href="${esc(url)}">${esc(label)} ↗</a>`;
const btn = (key, title, cls = "") =>
  `<button class="${cls}" data-act="${key}">${title}</button>`;
const busy = (j) => j.phase === "queued" || j.phase === "working";
let job,
  caps = {},
  timer,
  generation = 0,
  sending = false;
async function api(path, method = "GET", obj) {
  const res = await fetch("/api/" + path, {
    method,
    headers: { "X-Jiaqi": "1", "Content-Type": "application/json" },
    body: method === "POST" ? JSON.stringify(obj || {}) : undefined,
    signal: AbortSignal.timeout(90000),
  });
  let data = await res.json().catch(() => null);
  if (!res.ok)
    throw Error(
      data?.message ||
        {
          401: "请允许浏览器保存 Cookie 后刷新页面。",
          404: "行程不存在，或分享已撤销、过期。",
          429: "请求有点多，请稍后再试。",
        }[res.status] ||
        "服务暂时不可用，请稍后重试。",
    );
  return data;
}
function alertUser(error) {
  $("notice").textContent =
    error instanceof TypeError || error?.name === "TimeoutError"
      ? "连接中断，请刷新重试。已提交的行程可在「我的行程」找回。"
      : error.message;
  $("notice").hidden = false;
  $("notice").scrollIntoView({ block: "nearest" });
}
function defaults() {
  $("date").min = day(0);
  $("date").max = day(14);
  $("date").value = day(1);
  for (const id of ["me", "partner", "avoid"]) {
    $(id).add(new Option(id === "avoid" ? "不排除" : "都可以", ""));
    for (const type of ["拍照", "散步", "咖啡", "美食", "书店", "看展"])
      $(id).add(new Option(type, type));
  }
  $("me").value = "拍照";
  $("partner").value = "咖啡";
}
const textFields = ["area", "date", "note", "me", "partner", "avoid"];
const switches = ["indoor", "nearby", "online", "web", "ai"];
function read() {
  let b = {
    start: minutes($("start").value),
    end: minutes($("end").value),
    budget: Number($("budget").value),
  };
  for (const id of textFields) b[id] = $(id).value.trim();
  for (const id of switches) b[id] = $(id).checked && !$(id).disabled;
  return b;
}
function fill(b) {
  for (const id of [...textFields, "budget"]) $(id).value = b[id];
  for (const id of ["start", "end"]) $(id).value = clock(b[id]);
  for (const id of switches) $(id).checked = b[id] === true;
  mode();
}
function mode() {
  if (!caps.ready) return;
  $("web").disabled = !caps.web || !$("online").checked;
  $("ai").disabled = !caps.model;
  $("online").disabled = !(caps.map || caps.weather || caps.web);
  const b = read();
  let str = ["武汉精选地点"];
  if (b.ai) str.push("模型辅助");
  if (b.online && caps.weather) str.push("天气预报");
  if (b.online && caps.map) str.push("高德复核");
  else str.push("步行估算");
  if (b.web) str.push("网页检索");
  $("mode").textContent =
    str.join(" · ") + "。行程保留 30 天，费用与开放时间请现场核实。";
}
$("form").addEventListener("change", mode);
$("form").addEventListener("click", (e) => {
  const name = e.target.dataset.preset;
  if (!name) return;
  const [area, me, partner, note] = {
    quiet: ["楚河汉街", "书店", "咖啡", "想安静地看书，喝点咖啡，少走路"],
    sun: ["江汉路", "拍照", "散步", "想在江汉关拍照，沿街散步"],
    rain: ["东湖听涛", "看展", "美食", "想避雨看展，再一起吃饭"],
  }[name];
  let date = day(1);
  if (name === "rain" && new Date(date).getUTCDay() === 1) date = day(2);
  fill({
    ...read(),
    area,
    me,
    partner,
    note,
    date,
    indoor: name === "rain",
    nearby: name === "quiet",
    start: name === "rain" ? 600 : 840,
    end: name === "rain" ? 810 : 1020,
    avoid: "",
    budget: 160,
  });
});
async function create(replace) {
  if (sending) return;
  sending = true;
  $("notice").hidden = true;
  $("submit").disabled = true;
  const current = generation;
  try {
    const payload = {
      id: uid(),
      brief: replace ? job.brief : read(),
      memory: $("memory").checked,
    };
    if (replace) {
      payload.parent = job.id;
      payload.replace = replace;
    }
    const j = await api("jobs", "POST", payload);
    if (current === generation) location.hash = "job/" + j.id;
  } catch (e) {
    alertUser(e);
  } finally {
    sending = false;
    $("submit").disabled = false;
  }
}
$("form").onsubmit = (e) => {
  e.preventDefault();
  create();
};
function show(html) {
  $("view").innerHTML = html;
}
function ticket(p, shared = false) {
  const stops = p.stops
    .map((s, i) => {
      let q = encodeURIComponent("武汉 " + s.name);
      let map = external(
        "https://uri.amap.com/search?keyword=" + q + "&city=武汉&view=map",
        "高德地图",
      );
      let red = external(
        "https://www.xiaohongshu.com/search_result?keyword=" + q,
        "小红书搜攻略",
      );
      let n = p.stops[i + 1];
      return `<div class="stop"><div class="row"><b>${clock(s.start)} – ${clock(s.end)}</b>
      <span class="small">${s.indoor ? "室内" : "户外"} · ${s.type} · 约 ¥${s.cost}</span></div>
      <h3>${esc(s.name)}</h3><p>${esc(s.idea)}</p>
      <div class="line">${map} ${red} ${shared ? "" : btn("swap/" + s.id, "换这一站")}</div>
      ${n ? `<div class="walk">↓ &nbsp; ${n.measured ? "高德步行" : "预计步行"} ${n.walk} 分钟 ＋ 10 分钟机动</div>` : ""}</div>`;
    })
    .join("");
  return `<p class="kicker">${shared ? "来自朋友的邀请" : "02 &nbsp; / &nbsp; 双人行程"} &nbsp; · &nbsp; ${p.date}</p>
    <h2>${p.area}，我们这样逛</h2>
    <div class="row ticket"><strong>${clock(p.stops[0].start)} — ${clock(p.stops.at(-1).end)}　${p.stops.length} 站</strong>
    <span>双人约 <strong>¥${p.cost}</strong>${shared ? "" : " / ¥" + p.budget}</span></div>
    <div class="timeline">${stops}</div>
    <p class="small">从第一站开始，到最后一站结束，不含往返交通。部分站点为商圈建议，费用是双人参考值，营业、预约与实际步行请在出发前核实。</p>`;
}
function renderJob(j) {
  job = j;
  const p = j.plan;
  const controls = btn("edit", "调整条件") + btn("delete", "删除行程");
  if (busy(j)) {
    show(
      `<h2>正在安排你们的半天…</h2><p role="status">${j.phase === "queued" ? "已排队" : "正在挑选地点、核对时间和预算"}，可以离开页面，稍后从「我的行程」查看。</p>${btn("delete", "取消行程")}`,
    );
    timer = setTimeout(() => route(false), 1500);
    return;
  }
  if (!p?.stops?.length) {
    const alternatives = (p?.alternatives || [])
      .map((a, i) =>
        btn(
          "try/" + i,
          a.area !== j.brief.area
            ? "换到" + a.area
            : a.end !== j.brief.end
              ? "延至 " + clock(a.end)
              : "预算调到 ¥" + a.budget,
        ),
      )
      .join("");
    show(
      `<h2>这次没能排成</h2><p>${esc(p?.tip || "规划服务遇到问题。请调整条件后重试。")}</p><p class="small">${esc(p?.checks?.join(" ") || "")}</p><div class="line">${alternatives}</div><div class="line">${controls}</div><a href="#history">查看之前的行程</a>`,
    );
    return;
  }
  let sources = p.links
    .map((l) => `<li>${external(l.url, l.title)}</li>`)
    .join("");
  show(
    ticket(p) +
      `<details open><summary>为什么这样安排 · 第 ${p.rounds} 轮</summary>
    <ul class="small">${p.checks.map((c) => "<li>" + esc(c) + "</li>").join("")}${sources}</ul></details>
    <div class="line">${j.brief.indoor ? "" : btn("rain", "下雨了，改室内")}${j.brief.nearby ? "" : btn("less", "想少走路")}${p.cost > 0 ? btn("save", "换个更省的") : ""}</div>
    <div class="line">${controls}${btn("export", "导出日历")}</div>
    <div class="line">下次还想这样安排吗？ ${btn("vote/1", "喜欢", j.reaction === 1 ? "active" : "")}${btn("vote/-1", "少推荐", j.reaction === -1 ? "active" : "")}</div>
    ${btn("share", j.shared ? "重新生成分享链接" : "生成双人邀请链接", "primary")}
    <div id="link"></div><p class="small">持链接者可见日期、路线和估算费用。链接最多有效 7 天，重新生成将使旧链接失效。</p>
    ${j.shared ? btn("revoke", "撤销分享") : ""}`,
  );
}
function calendar() {
  const p = job.plan;
  const time = (n) =>
    p.date.replaceAll("-", "") + "T" + clock(n).replace(":", "") + "00";
  const stamp = new Date()
    .toISOString()
    .replace(/[-:]/g, "")
    .replace(/\.\d{3}/, "");
  const events = p.stops.map((s) =>
    [
      "BEGIN:VEVENT",
      "UID:" + job.id + s.id + "@jiaqi",
      "DTSTAMP:" + stamp,
      "DTSTART;TZID=Asia/Shanghai:" + time(s.start),
      "DTEND;TZID=Asia/Shanghai:" + time(s.end),
      "SUMMARY:佳期 · " + s.type,
      "LOCATION:武汉 " + s.name.replace(/[\r\n,;\\\\]/g, " "),
      "END:VEVENT",
    ].join("\r\n"),
  );
  const text = [
    "BEGIN:VCALENDAR",
    "VERSION:2.0",
    "PRODID:-//Jiaqi//Wuhan//ZH",
    ...events,
    "END:VCALENDAR",
    "",
  ].join("\r\n");
  let a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([text], { type: "text/calendar" }));
  a.download = "佳期-" + p.date + ".ics";
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 2000);
}
$("view").onclick = async (e) => {
  const el = e.target.closest("button");
  if (!el || el.disabled) return;
  const [action, arg] = el.dataset.act.split("/");
  el.disabled = true;
  try {
    const path = "jobs/" + job?.id;
    if (action === "try") {
      fill({ ...job.brief, ...job.plan.alternatives[Number(arg)] });
      await create();
    }
    if (action === "swap") await create(arg);
    if (["rain", "less", "save"].includes(action)) {
      const changes = {
        rain: { indoor: true },
        less: { nearby: true },
        save: { budget: Math.floor(job.plan.cost * 0.8) },
      };
      fill({ ...job.brief, ...changes[action] });
      await create();
    }
    if (action === "edit") {
      fill(job.brief);
      location.hash = "new";
    }
    if (action === "export") calendar();
    if (action === "delete" && confirm("删除行程和关联分享？")) {
      await api(path, "DELETE");
      location.hash = "history";
    }
    if (
      action === "clear" &&
      confirm("清空所有行程、评价和分享？此操作不可恢复。")
    ) {
      await api("jobs", "DELETE");
      await route();
    }
    if (action === "vote") {
      let vote = Number(arg) === job.reaction ? 0 : Number(arg);
      await api(path + "/feedback/" + vote, "POST");
      job.reaction = vote;
      document
        .querySelectorAll('[data-act^="vote/"]')
        .forEach((b) =>
          b.classList.toggle("active", b.dataset.act === "vote/" + vote),
        );
    }
    if (action === "share") {
      let data = await api(path + "/share", "POST");
      let url = location.origin + location.pathname + "#invite/" + data.key;
      job.shared = true;
      renderJob(job);
      $("link").innerHTML =
        '<label>邀请链接<input readonly id="invite"></label>' +
        btn("copy", "复制链接");
      $("invite").value = url;
      $("invite").select();
    }
    if (action === "copy") {
      try {
        await navigator.clipboard.writeText($("invite").value);
        el.textContent = "已复制";
      } catch {
        $("invite").select();
        el.textContent = "请手动复制";
      }
    }
    if (action === "revoke") {
      await api(path + "/share", "DELETE");
      job.shared = false;
      renderJob(job);
    }
  } catch (err) {
    alertUser(err);
  } finally {
    el.disabled = false;
  }
};
async function route(scroll = true) {
  const seq = ++generation;
  clearTimeout(timer);
  $("notice").hidden = true;
  const [page, arg] = location.hash.slice(1).split("/");
  const home = !["job", "history", "invite", "about"].includes(page);
  $("form").hidden = !home;
  $("view").hidden = home;
  document
    .querySelectorAll("nav a")
    .forEach((a) =>
      a.toggleAttribute(
        "aria-current",
        a.hash === (home ? "#new" : "#history"),
      ),
    );
  if (scroll) window.scrollTo(0, 0);
  if (home) return;
  if (scroll) show('<p role="status">正在打开…</p>');
  try {
    if (page === "job") {
      const j = await api("jobs/" + encodeURIComponent(arg));
      if (seq === generation) renderJob(j);
    } else if (page === "history") {
      let jobs = await api("jobs");
      if (seq !== generation) return;
      show(
        '<h2>我的行程</h2><p class="small">本浏览器最近 30 天的 40 条记录</p>' +
          (jobs
            .map(
              (
                j,
              ) => `<div class="history"><div class="row"><a href="#job/${j.id}">${j.brief.date} · ${j.brief.area} →</a><span class="small">${busy(j) ? "规划中" : j.plan?.stops.length ? "¥" + j.plan.cost : "待调整"} ${j.shared ? "· 已分享" : ""}</span></div>
        <p>${j.plan?.stops.map((s) => esc(s.name)).join(" → ") || clock(j.brief.start) + " – " + clock(j.brief.end)}</p></div>`,
            )
            .join("") +
            (jobs.length
              ? btn("clear", "清空全部行程")
              : '<p>还没有行程，<a href="#new">安排第一次约会</a>。</p>')),
      );
    } else if (page === "invite") {
      const plan = await api("shared", "POST", { key: arg });
      if (seq === generation)
        show(ticket(plan, true) + '<a href="#new">我也想做一份计划 →</a>');
    } else
      show(`<h2>数据与隐私</h2><p>无需账号。行程、心愿和评价存于服务器，通过当前浏览器的 Cookie 访问，30 天后自动清理。在「我的行程」可以立即删除，关联分享随之失效。</p>
      <p>默认使用片区地点库。勾选联网后，天气使用武汉市级预报（${external("https://open-meteo.com/", "Open-Meteo")}，备用预报按时段整理自 ${external("https://api.met.no/", "MET Norway")}，${external("https://creativecommons.org/licenses/by/4.0/", "CC BY 4.0")}），步行查询发送地点名和坐标给高德。网页检索会把地点关键词发送给 Brave Search，不会发送私人心愿。</p>
      <p>选择模型辅助会把心愿和候选路线发给服务方配置的模型。不要输入敏感信息。地图和小红书链接会在新窗口打开外部服务。</p><a href="#new">回到规划</a>`);
  } catch (e) {
    if (seq === generation) {
      show('<a href="#history">返回我的行程</a>');
      alertUser(e);
    }
  }
}
async function boot() {
  defaults();
  try {
    caps = await api("config");
    caps.ready = true;
    $("caps").textContent =
      "当前可用功能包括" +
      [
        "本地规则",
        caps.map && "高德",
        caps.weather && "天气",
        caps.web && "Brave 网页检索",
        caps.model && "模型辅助",
      ]
        .filter(Boolean)
        .join("、") +
      "。外部服务默认关闭。";
    mode();
    $("submit").disabled = false;
    window.onhashchange = () => route();
    await route();
  } catch (e) {
    $("mode").textContent = "请刷新页面重试。";
    alertUser(e);
  }
}
boot();
