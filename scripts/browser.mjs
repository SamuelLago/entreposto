import {
  chromium,
  request,
} from "../frontend/node_modules/playwright/index.mjs";
import fs from "node:fs";
import { execFileSync } from "node:child_process";
import path from "node:path";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
process.chdir(fileURLToPath(new URL("..", import.meta.url)));
const mode = process.argv[2] || "screens";
assert.ok(
  ["screens", "propagation", "intervention", "intervention-unknown"].includes(
    mode,
  ),
  "Cenário de navegador inválido.",
);
const base =
  mode === "propagation" ? "https://localhost:8444" : "https://localhost:8443";
const run = new Date().toISOString().replace(/[:.]/g, "-") + "-" + mode;
const out = path.resolve("evidence", run);
fs.mkdirSync(out, { recursive: true });
const write = (name, data) =>
  fs.writeFileSync(
    path.join(out, name + ".json"),
    JSON.stringify(data, null, 2),
  );
let http, browser, context, page;
let tracing = false;
let failure;
let browserVersion;
const errors = [];
const tokens = {};
async function call(url, method = "GET", data, who = "admin") {
  const r = await http.fetch(url, {
    method,
    data,
    headers: tokens[who] ? { Authorization: "Bearer " + tokens[who] } : {},
  });
  const value = await r.json();
  assert.equal(r.status(), 200, JSON.stringify(value));
  return value;
}
const captures = [];
async function login(email) {
  await page.goto(base);
  if (await page.getByRole("button", { name: "Sair da conta" }).isVisible())
    await page.getByRole("button", { name: "Sair da conta" }).click();
  await page
    .getByLabel("E-mail", { exact: true })
    .fill(email + "@example.test");
  await page.getByLabel("Senha", { exact: true }).fill("DemoLocal!2026");
  await page.getByRole("button", { name: "Entrar na plataforma" }).click();
  await page.locator("aside").waitFor();
}
async function shot(name, verified) {
  await page.evaluate(() => document.fonts.ready);
  await page.screenshot({
    path: path.join(out, name + ".png"),
    fullPage: false,
  });
  captures.push({
    name,
    verified,
    at: new Date().toISOString(),
    url: page.url(),
  });
  write("screenshots", captures);
}
async function fault(service, name, remaining) {
  return call(
    (service === "catalog"
      ? "/stock"
      : service === "payment"
        ? "/payment"
        : "") + "/api/lab/faults",
    "POST",
    { name, remaining },
  );
}
async function waitOrder(id, states) {
  const deadline = Date.now() + 90_000;
  let o;
  do {
    o = await call("/api/orders/" + id, "GET", undefined, "buyer");
    if (states.includes(o.state)) return o;
    await page.waitForTimeout(100);
  } while (Date.now() < deadline);
  throw Error(`Pedido ${id} não convergiu: ${o.state}.`);
}
async function createOrder() {
  const q = await call(
    "/api/quotes",
    "POST",
    { lines: [{ variant_id: "v-01", quantity: 1 }] },
    "buyer",
  );
  const r = await http.post("/api/orders", {
    data: { quote_id: q.id },
    headers: {
      Authorization: "Bearer " + tokens.buyer,
      "Idempotency-Key": crypto.randomUUID(),
    },
  });
  assert.equal(r.status(), 200);
  return r.json();
}
async function showOrder(id) {
  await page
    .locator("nav")
    .getByRole("button", { name: "Meus pedidos", exact: true })
    .click();
  await page
    .getByRole("row")
    .filter({ hasText: "#" + id.slice(0, 8) })
    .getByRole("button", { name: "Acompanhar" })
    .click();
  await page.locator(".order-detail").waitFor();
}
try {
  write(
    "provenance",
    JSON.parse(
      execFileSync("python3", ["scripts/provenance.py"], { encoding: "utf8" }),
    ),
  );
  http = await request.newContext({ baseURL: base, ignoreHTTPSErrors: true });
  for (const [role, email] of [
    ["admin", "admin"],
    ["buyer", "lojista1"],
  ])
    tokens[role] = (
      await call(
        "/api/auth/login",
        "POST",
        { email: email + "@example.test", password: "DemoLocal!2026" },
        "none",
      )
    ).token;
  browser = await chromium.launch({
    headless: true,
    channel: process.env.B2B_BROWSER_CHANNEL,
  });
  context = await browser.newContext({
    viewport: { width: 1440, height: 1000 },
    deviceScaleFactor: 1,
    locale: "pt-BR",
    timezoneId: "America/Sao_Paulo",
    ignoreHTTPSErrors: true,
  });
  await context.tracing.start({
    screenshots: true,
    snapshots: true,
    sources: false,
  });
  tracing = true;
  page = await context.newPage();
  page.on("pageerror", (e) => errors.push(String(e)));
  if (mode === "propagation") {
    const warmupStart = performance.now();
    let baseline;
    for (;;) {
      baseline = await Promise.all(
        [
          "/api/lab/status",
          "/stock/api/lab/status",
          "/payment/api/lab/status",
        ].map((p) => call(p)),
      );
      const pending = baseline.reduce((s, x) => s + x.outbox.pending, 0),
        total = baseline.reduce((s, x) => s + x.outbox.total, 0);
      if (pending === 0 && baseline[0].consumer.processed >= total) break;
      if (performance.now() - warmupStart > 300000)
        throw Error("Pré-condição: fila não drenou em cinco minutos");
      await new Promise((r) => setTimeout(r, 1000));
    }
    assert.ok(baseline.every((x) => x.faults.length === 0));
    write("baseline", {
      warmup_ms: performance.now() - warmupStart,
      services: baseline,
    });
    await login("lojista1");
    await page
      .locator("nav")
      .getByRole("button", { name: "Fornecedores", exact: true })
      .click();
    await page.getByLabel("Fornecedor da vitrine").selectOption("supplier-1");
    await page.getByLabel("Buscar produtos").fill("Caderno");
    const offer = (await call("/stock/api/catalog/offers")).find(
      (x) => x.id === "o-1-01",
    );
    let version = offer.source_version;
    const rows = [];
    for (let round = 1; round <= 5; round++) {
      for (let i = 1; i <= 100; i++) {
        const start = performance.now();
        version++;
        const updated = await call(
          "/stock/api/catalog/offers/o-1-01/inventory",
          "PUT",
          { physical: 100 + i, source_version: version },
        );
        const apiMs = performance.now() - start;
        await page.waitForFunction(
          (v) =>
            Number(
              document
                .querySelector('[data-testid="product-v-01"]')
                ?.getAttribute("data-source-version"),
            ) === v,
          version,
          { timeout: 15000, polling: 25 },
        );
        const visibleMs = performance.now() - start;
        rows.push({
          round,
          sample: i,
          version,
          physical: updated.physical,
          api_ms: apiMs,
          browser_ms: visibleMs,
          within_5s: visibleMs <= 5000,
        });
        write("raw", rows);
        await page.waitForTimeout(
          Math.max(0, 1000 - (performance.now() - start)),
        );
      }
      console.log(
        JSON.stringify({
          round,
          samples: rows.length,
          max_ms: Math.max(...rows.map((x) => x.browser_ms)),
        }),
      );
    }
    const stats = (key) => {
      const a = rows.map((x) => x[key]).sort((a, b) => a - b);
      const p = (q) => a[Math.ceil(q * a.length) - 1];
      return { median: p(0.5), p95: p(0.95), p99: p(0.99), max: a.at(-1) };
    };
    const aboveThreshold = rows.filter((x) => !x.within_5s).length;
    write("summary", {
      samples: rows.length,
      api_ms: stats("api_ms"),
      browser_ms: stats("browser_ms"),
      above_5s: aboveThreshold,
      status: aboveThreshold === 0 ? "PASSED" : "FAILED",
      clock:
        "performance.now no mesmo controlador; intervalo de 500 ms entre consultas da interface",
      normal_scenario: true,
    });
    await shot("RNF02-vitrine-verificada", rows.at(-1));
    assert.equal(aboveThreshold, 0, "A propagação excedeu o limite de 5 s.");
  } else if (["intervention", "intervention-unknown"].includes(mode)) {
    const initial = (await call("/stock/api/catalog/offers")).find(
      (x) => x.id === "o-1-01",
    );
    await call("/stock/api/catalog/offers/o-1-01/inventory", "PUT", {
      physical: 100,
      source_version: initial.source_version + 1,
    });
    const unknownMode = mode === "intervention-unknown";
    const faultService = unknownMode ? "payment" : "catalog",
      faultName = unknownMode ? "payment_before" : "commit_before";
    await fault(faultService, faultName, 100);
    const o = await createOrder();
    const start = performance.now();
    const states = [];
    try {
      for (;;) {
        const state = await call("/api/orders/" + o.id);
        states.push({
          elapsed_ms: performance.now() - start,
          state: state.state,
        });
        write("states", states);
        if (state.state === "NEEDS_ATTENTION") break;
        if (performance.now() - start > 370000)
          throw Error("Intervenção não sinalizada");
        await page.waitForTimeout(1000);
      }
      const evidence = await call(
        "/stock/api/lab/evidence?correlation=" + o.id,
      );
      assert.equal(evidence.reservation.state, "HELD");
      write("before-retry", {
        order: await call("/api/orders/" + o.id),
        catalog: evidence,
        payment: await call("/payment/api/lab/evidence?correlation=" + o.id),
      });
      await login("admin");
      await page
        .locator("nav")
        .getByRole("button", { name: "Pedidos", exact: true })
        .click();
      await page
        .getByRole("row")
        .filter({ hasText: "#" + o.id.slice(0, 8) })
        .getByRole("button", { name: "Acompanhar" })
        .click();
      await page.getByRole("button", { name: "Retomar recuperação" }).waitFor();
      await shot(
        "11-intervencao-necessaria",
        await call("/api/orders/" + o.id),
      );
      await fault(faultService, faultName, 0);
      await page.getByRole("button", { name: "Retomar recuperação" }).click();
      const final = await waitOrder(o.id, ["CONFIRMED"]);
      assert.ok(states.at(-1).elapsed_ms >= 300000);
      write("summary", {
        status: "PASSED",
        elapsed_until_intervention_ms: states.at(-1).elapsed_ms,
        final,
      });
      await page.locator(".badge.green").waitFor();
      await shot("11b-recuperacao-retomada", final);
    } finally {
      await fault(faultService, faultName, 0);
    }
  } else {
    const offers = await call("/stock/api/catalog/offers");
    for (const o of offers.filter(
      (x) => x.id.startsWith("o-") && !x.id.endsWith("-29"),
    ))
      await call("/stock/api/catalog/offers/" + o.id + "/inventory", "PUT", {
        physical: Math.max(o.physical, 30),
        source_version: o.source_version + 1,
      });
    for (const id of [
      "o-1-01",
      "o-2-01",
      "o-3-01",
      "o-1-02",
      "o-2-02",
      "o-3-02",
    ])
      await call("/stock/api/catalog/offers/" + id, "PUT", {
        price_cents: id === "o-1-01" ? 2000 : id === "o-2-02" ? 3000 : 20000,
        safety: 0,
      });
    await login("lojista1");
    await page.getByTestId("product-v-01").waitFor();
    await shot("01-catalogo", { offers: (await call("/api/catalog")).length });
    await page
      .getByTestId("product-v-01")
      .getByRole("button", { name: "Detalhes de Caderno pontilhado" })
      .click();
    await shot("01b-comparacao", {
      offers: (await call("/api/catalog")).filter(
        (x) => x.variant_id === "v-01",
      ),
    });
    await page.keyboard.press("Escape");
    await page.getByRole("dialog").waitFor({ state: "hidden" });
    assert.equal(
      await page
        .getByTestId("product-v-01")
        .getByRole("button", { name: "Detalhes de Caderno pontilhado" })
        .evaluate((button) => button === document.activeElement),
      true,
    );
    await page
      .getByTestId("product-v-01")
      .getByRole("button", { name: "Adicionar Caderno pontilhado" })
      .click();
    await page
      .getByTestId("product-v-02")
      .getByRole("button", { name: "Adicionar Luminária de mesa" })
      .click();
    await page
      .locator("nav")
      .getByRole("button", { name: "Meu carrinho" })
      .click();
    const quoteResponse = page.waitForResponse(
      (r) => r.url().endsWith("/api/quotes") && r.request().method() === "POST",
    );
    await page
      .getByRole("button", { name: "Calcular melhor combinação" })
      .click();
    const quote = await (await quoteResponse).json();
    assert.equal(quote.result.groups.length, 2);
    await page.locator(".quote-groups").waitFor();
    await shot("05-carrinho-cotacao", quote);
    const orderResponse = page.waitForResponse(
      (r) => r.url().endsWith("/api/orders") && r.request().method() === "POST",
    );
    await page.getByRole("button", { name: "Confirmar pedido" }).click();
    const order = await (await orderResponse).json();
    await waitOrder(order.id, ["CONFIRMED"]);
    await page.locator(".badge.green").waitFor();
    await shot("06-pedido-confirmado", await call("/api/orders/" + order.id));
    await page
      .locator("nav")
      .getByRole("button", { name: "Fornecedores", exact: true })
      .click();
    await page.getByLabel("Fornecedor da vitrine").selectOption("supplier-2");
    await page
      .getByRole("heading", { name: "Casa Horizonte", exact: true })
      .waitFor();
    await shot("04-vitrine-exclusiva", {
      supplier_id: "supplier-2",
      offers: (await call("/api/catalog?supplier=supplier-2")).length,
    });
    await fault("payment", "payment_decline", 1);
    let declined = await createOrder();
    await waitOrder(declined.id, ["REJECTED"]);
    await showOrder(declined.id);
    await shot(
      "07-recusa-compensada",
      await call("/api/orders/" + declined.id),
    );
    await fault("payment", "payment_after", 1);
    await fault("payment", "payment_query", 3);
    let unknown = await createOrder();
    await waitOrder(unknown.id, ["PAYMENT_UNKNOWN"]);
    await showOrder(unknown.id);
    await shot(
      "08-pagamento-desconhecido",
      await call("/api/orders/" + unknown.id),
    );
    await fault("payment", "payment_query", 0);
    await waitOrder(unknown.id, ["CONFIRMED"]);
    await page.locator(".badge.green").waitFor();
    await shot("08b-reconciliacao", await call("/api/orders/" + unknown.id));
    await login("fornecedor1");
    await page
      .getByRole("heading", { name: "Inventário dos fornecedores" })
      .waitFor();
    await shot(
      "03-estoque-atp",
      (await call("/stock/api/catalog/offers")).filter(
        (x) => x.supplier_id === "supplier-1",
      ),
    );
    await page
      .locator("nav")
      .getByRole("button", { name: "Importar inventário" })
      .click();
    await page
      .getByLabel("Conteúdo do arquivo")
      .fill(
        "sku,physical,source_version\nSKU-01,50,101\nINEXISTENTE,4,101\nSKU-02,dez,101",
      );
    const previewResponse = page.waitForResponse(
      (r) =>
        r.url().endsWith("/api/catalog/imports/preview") &&
        r.request().method() === "POST",
    );
    await page.getByRole("button", { name: "Validar e visualizar" }).click();
    const preview = await (await previewResponse).json();
    assert.equal(preview.errors.length, 2);
    assert.ok(
      preview.errors.some(
        (x) =>
          x.message === "Saldo e versão devem ser números inteiros válidos.",
      ),
    );
    await page.locator(".import-summary").waitFor();
    await page
      .getByText("Linha 4: Saldo e versão devem ser números inteiros válidos.")
      .waitFor();
    await shot("02-importacao-com-erros", { preview, applied: false });
    assert.equal(
      await page
        .getByRole("button", { name: "Aplicar lote completo" })
        .isDisabled(),
      true,
    );
    await login("admin");
    await fault("catalog", "relay_pause", 100);
    const o = (await call("/stock/api/catalog/offers")).find(
      (x) => x.id === "o-1-01",
    );
    await call("/stock/api/catalog/offers/" + o.id + "/inventory", "PUT", {
      physical: 50,
      source_version: o.source_version + 1,
    });
    await page
      .locator("nav")
      .getByRole("button", { name: "Laboratório", exact: true })
      .click();
    await page.getByRole("heading", { name: "Estoque e reservas" }).waitFor();
    await shot("09-publicacao-pendente", await call("/stock/api/lab/status"));
    await fault("catalog", "relay_pause", 0);
    await page.waitForFunction(() => {
      const p = [...document.querySelectorAll(".lab-grid .panel")].find(
        (x) => x.querySelector("h2")?.textContent === "Estoque e reservas",
      );
      const row = [...(p?.querySelectorAll(".stat-line") || [])].find((x) =>
        x.textContent?.includes("Publicações pendentes"),
      );
      return row?.querySelector("b")?.textContent === "0";
    });
    await shot(
      "09b-publicacao-recuperada",
      await call("/stock/api/lab/status"),
    );
    await page
      .locator("nav")
      .getByRole("button", { name: "Auditoria", exact: true })
      .click();
    await page.getByLabel("Correlação da auditoria").fill(order.id);
    await page.waitForFunction((id) => {
      const rows = [...document.querySelectorAll("tbody tr")];
      return rows.length > 0 && rows.every((r) => r.textContent.includes(id));
    }, order.id);
    await page.getByText("ORDER_CONFIRMED", { exact: true }).waitFor();
    await shot(
      "10-auditoria-pedido",
      await call("/api/audit?correlation=" + order.id),
    );
  }
  if (mode === "screens") {
    await page.setViewportSize({ width: 390, height: 844 });
    await login("lojista1");
    await page.getByTestId("product-v-01").waitFor();
    assert.ok(
      await page
        .locator("nav")
        .evaluate((nav) => nav.scrollWidth === nav.clientWidth),
      "A navegação deve caber na largura da tela.",
    );
    await shot("12-catalogo-mobile", { width: 390, role: "RETAILER" });
    const logout = page.getByRole("button", { name: "Sair da conta" });
    assert.ok(await logout.isVisible());
    await logout.click();
    await page.getByRole("button", { name: "Entrar na plataforma" }).waitFor();
  }
  assert.deepEqual(errors, []);
  browserVersion = browser.version();
} catch (e) {
  failure = e;
  await page
    ?.screenshot({ path: path.join(out, "failure.png"), fullPage: true })
    .catch(console.error);
} finally {
  for (const cleanup of [
    () =>
      tracing && context.tracing.stop({ path: path.join(out, "trace.zip") }),
    () => browser?.close(),
    () => http?.dispose(),
  ]) {
    try {
      await cleanup();
    } catch (e) {
      console.error(e);
      failure ??= e;
    }
  }
}
if (failure) {
  write("result", { status: "FAILED", mode, error: String(failure), errors });
  throw failure;
}
write("result", {
  status: "PASSED",
  mode,
  browser: browserVersion,
  viewport: { width: 1440, height: 1000 },
  locale: "pt-BR",
  errors,
});
console.log(out);
