const { chromium } = require("playwright-core");
const assert = require("node:assert/strict");
const base = process.env.BASE_URL || "http://127.0.0.1:18742/";
(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROME,
    headless: true,
  });
  const errors = [];
  try {
    const page = await browser.newPage({
      viewport: { width: 1160, height: 850 },
    });
    page.on("pageerror", (e) => errors.push(e.message));
    page.on("dialog", (dlg) => dlg.accept());
    const click = (name) =>
      page.getByRole("button", { name, exact: true }).first().click();
    const shot = async (name) => {
      assert(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth,
        ),
      );
      if (process.env.SHOTS)
        await page.screenshot({
          path: process.env.SHOTS + "/" + name + ".png",
          fullPage: true,
        });
    };
    await page.goto(base);
    await page.locator("form#create").waitFor();
    await shot("home");
    await page.setViewportSize({ width: 360, height: 780 });
    await shot("mobile");
    await page.locator("[name=budget]").fill("300");
    // Leave time for the first verified transfer even if the ranking selects a museum.
    await page.locator("[name=start]").fill("10:00");
    const missing = await page.getByText(/未配置，无法规划/).count();
    if (missing) {
      await click("生成行程");
      await page.getByText(/未配置服务/).first().waitFor();
      assert.equal(await page.locator("article").count(), 0);
      await page.reload();
      await page.getByText(/未配置服务/).first().waitFor();
      await click("删除行程");
      await page.getByText("暂无行程").waitFor();
      assert.deepEqual(errors, []);
      console.log("PASS browser reports missing providers, no fabricated plans, reload and delete");
      return;
    }
    for (const k of ["map","model","web"]) await page.locator('[name="'+k+'"]').check();
    await click("生成行程");
    const card = page.locator("article").first();
    await card.getByText("待本人核实", { exact: true }).waitFor();
    await shot("plan");
    const numbers = card.locator("input[type=number]");
    assert.equal(await numbers.count(), 3);
    for (const [i, v] of ["0", "0", "10"].entries())
      await numbers.nth(i).fill(v);
    await card.locator("[type=checkbox]").check();
    await numbers.nth(2).fill("600");
    const rejected = page.waitForResponse(r => r.url().endsWith("/verify"));
    await click("按核实结果重算");
    assert.equal((await rejected).status(), 422);
    await page.getByText(/单段步行超出/).first().waitFor();
    await numbers.nth(2).fill("10");
    const accepted = page.waitForResponse(r => r.url().endsWith("/verify"));
    await click("按核实结果重算");
    assert.equal((await accepted).status(), 200);
    await click("采纳这个版本");
    await page.getByText(/当前安排/).waitFor();
    await page.reload();
    await page.getByText(/当前安排/).waitFor();
    await shot("adopted");
    assert.equal(await page.getByText(/分享|邀请/).count(), 0);
    await click("删除行程");
    await page.getByText("暂无行程").waitFor();
    assert.deepEqual(errors, []);
    console.log(
      "PASS personal web form, verify, adopt, reload, delete, responsive widths",
    );
  } catch (e) {
    console.error(errors);
    throw e;
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
