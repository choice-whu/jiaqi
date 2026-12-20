const { chromium } = require("playwright-core");
const assert = require("node:assert/strict");
const base = process.env.BASE_URL || "http://127.0.0.1:18742/";
const screenshot = async (page, name) => {
  if (process.env.SHOTS)
    await page.screenshot({
      path: process.env.SHOTS + "/" + name + ".png",
      fullPage: true,
    });
  assert.equal(
    await page.evaluate(() => document.body.scrollWidth <= innerWidth),
    true,
  );
};
(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROME,
    headless: true,
  });
  const errors = [];
  try {
    let a = await browser.newPage({ viewport: { width: 1320, height: 970 } });
    let b = await browser.newPage({
      viewport: { width: 390, height: 844 },
      isMobile: true,
      hasTouch: true,
    });
    for (const page of [a, b]) {
      page.on("pageerror", (e) => errors.push(String(e)));
      page.setDefaultTimeout(20000);
      await page.goto(base);
      await page.waitForSelector("#submit:enabled");
    }
    await screenshot(a, "home");
    await screenshot(b, "mobile");
    await a.fill("#note", "私人心愿，仅两人可知。拍照，然后咖啡。");
    if (process.env.LIVE) {
      await a.click("#privacy summary");
      await a.check("#online");
    }
    await a.click("#submit");
    await a.waitForSelector(".stop");
    const old = a.url();
    const names = await a.locator(".stop h3").allTextContents();
    console.log(names, await a.locator("details[open] ul").innerText());
    assert.ok(names.length >= 2);
    await screenshot(a, "plan");
    await a.locator(".stop button").first().click();
    await a.waitForURL((url) => url.href !== old);
    await a.waitForSelector(".stop");
    const updated = await a.locator(".stop h3").allTextContents();
    assert.ok(
      !updated.includes(names[0]) &&
        names.slice(1).every((n) => updated.includes(n)),
    );
    await a.click('[data-act="vote/1"]');
    await a.waitForSelector('[data-act="vote/1"].active');
    const [download] = await Promise.all([
      a.waitForEvent("download"),
      a.click('[data-act="export"]'),
    ]);
    assert.ok(
      require("node:fs")
        .readFileSync(await download.path(), "utf8")
        .includes("BEGIN:VEVENT"),
    );
    await a.click('[data-act="share"]');
    const url = await a.inputValue("#invite");
    await b.goto(a.url());
    await b.waitForSelector("#notice:not([hidden])");
    await b.goto(url);
    await b.waitForSelector(".stop");
    assert.equal(await b.locator(".stop button").count(), 0);
    assert.ok(!(await b.locator("body").innerText()).includes("私人心愿"));
    await screenshot(b, "invite");
    await a.click('[data-act="revoke"]');
    await a.waitForSelector('[data-act="revoke"]', { state: "detached" });
    await b.reload();
    await b.waitForSelector("#notice:not([hidden])");
    const beforeRain = a.url();
    await a.click('[data-act="rain"]');
    await a.waitForURL((url) => url.href !== beforeRain);
    await a.waitForSelector(".stop");
    assert.ok(!(await a.locator(".timeline").innerText()).includes("户外"));
    await a.click('[data-act="edit"]');
    await a.waitForSelector("#form:not([hidden])");
    await a.fill("#budget", "0");
    await a.click("#submit");
    await a.waitForSelector('#view h2:has-text("这次没能排成")');
    await a.locator('[data-act^="try/"]').first().click();
    await a.waitForSelector(".stop");
    await a.click('nav a[href="#history"]');
    await a.waitForSelector(".history");
    assert.equal(await a.locator(".history").count(), 5);
    a.on("dialog", (d) => d.accept());
    await a.click('[data-act="clear"]');
    await a.waitForSelector(".history", { state: "detached" });
    assert.deepEqual(errors, []);
    console.log(
      "PASS mobile, ownership, replacement, vote, calendar, invite, revoke, indoor replan, infeasibility, delete",
    );
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
