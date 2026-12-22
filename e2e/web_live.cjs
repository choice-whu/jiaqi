// Public-API smoke test. No fabricated owner verification, reservations or payments.
const { chromium } = require("playwright-core");
const assert = require("node:assert/strict");
const base = new URL(process.env.BASE_URL);
(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME, headless: true});
  const ctx = await browser.newContext({ viewport: { width: 390, height: 850 } });
  const page = await ctx.newPage();
  const errors = [];
  page.on("pageerror", e => errors.push(e.message));
  page.on("dialog", d => d.accept());
  const click = name => page.getByRole("button", {name, exact:true}).first().click();
  let created = false;
  try {
    const ready = page.waitForResponse(r => r.url().endsWith("/api/v2/config"));
    await page.goto(base.href, {timeout:90000});
    assert.equal((await ready).status(), 200);
    created = true;
    await page.locator("[name=area]").selectOption("东湖听涛");
    await page.locator("[name=start]").fill("10:00");
    await page.locator("[name=end]").fill("18:00");
    await page.locator("[name=walk]").fill("60");
    await page.locator("[name=budget]").fill("500");
    await page.locator("[name=note]").fill("湖北省博物馆看展，查营业时间，附近喝咖啡");
    for (const k of ["map","web","model"]) await page.locator('[name="'+k+'"]').check();
    const planned = page.waitForResponse(r => r.url().includes("/plans/") && r.status() === 200,
      {timeout:70000});
    await click("生成行程");
    const result = await (await planned).json();
    assert(result.stops.length && result.stops.every(s => !s.estimated && s.poiId));
    assert(result.legs.length && result.legs.every(l => l.seconds > 0 && !l.walkEstimated));
    assert(result.trace.some(t => t.actor === "MODEL"));
    assert(result.tools.some(t => t.provider === "BRAVE" && t.status === "OK" && t.resultCount > 0));
    await page.locator("article").first().waitFor();
    await page.reload();
    await page.locator("article").first().waitFor();
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await click("删除行程");
    await page.getByText("暂无行程").waitFor();
    assert.deepEqual(errors, []);
    console.log("PASS mobile web live plan, sources, route, reload and deletion", result.validation);
  } finally {
    try {
      if (created) {
        const erased = await ctx.request.delete(new URL("/api/v2/me",base).href, {
          data:{confirm:true}, headers:{"X-Jiaqi":"1", "Idempotency-Key":require("node:crypto").randomUUID()}
        });
        assert.equal(erased.status(),200);
      }
    } finally {
      await browser.close();
    }
  }
})().catch(e => { console.error(e.message); process.exitCode=1; });
