import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { test, expect } from "@playwright/test";

const site = process.env.FAMILY_TEST_SITE || "http://127.0.0.1:4187";
const android = process.env.SANGI_ANDROID_SERIAL;
test.use({ channel: "chrome", baseURL: site });
test("phone onboarding, single-use pairing, private daily journal and disconnect", async ({
  page,
  request,
  browser,
}) => {
  const api = (process.env.SANGI_FAMILY_API || "http://127.0.0.1:18791") + "/v1/family";
  const headers = { Authorization: "Bearer fixture-only" };
  expect(
    (await (await request.get(api + "/config")).json()).localEmulator,
  ).toBe(true);
  expect(
    await (await request.get(api + "/device", { headers })).json(),
  ).toEqual({});
  async function enter(tab, name, phone, direct = false, returning = false) {
    await tab.goto(site);
    await expect(
      tab.getByRole("heading", { name: "Sign in to Sangi" }),
    ).toBeVisible();
    await expect(tab.getByRole("navigation")).toHaveCount(0);
    if (direct) {
      await tab.getByRole("link", { name: "Sign up" }).click();
      await tab.getByLabel("Your name").fill(name);
      await tab.getByLabel("Your family role").fill("Caregiver");
    }
    await tab.getByLabel("Mobile number").fill(phone.slice(3));
    await tab
      .getByRole("button", {
        name: direct ? "Sign up" : "Sign in",
        exact: true,
      })
      .click();
    if (!direct && !returning) {
      await expect(tab).toHaveURL(/#sign-up$/);
      await expect(tab.getByLabel("Mobile number")).toHaveValue(phone.slice(3));
      const inbox = await (
        await request.get(
          "http://127.0.0.1:19199/emulator/v1/projects/demo-sangi/verificationCodes",
        )
      ).json();
      expect(
        inbox.verificationCodes.filter((row) => row.phoneNumber === phone),
      ).toHaveLength(0);
      await tab.getByLabel("Your name").fill(name);
      await tab.getByLabel("Your family role").fill("Caregiver");
      await tab.getByRole("button", { name: "Sign up", exact: true }).click();
    }
    await expect(tab.locator("[name=otp]")).toBeVisible();
    const messages = await (
      await request.get(
        "http://127.0.0.1:19199/emulator/v1/projects/demo-sangi/verificationCodes",
      )
    ).json();
    const otp = messages.verificationCodes.findLast(
      (m) => m.phoneNumber === phone,
    ).code;
    await tab.locator("[name=otp]").fill(otp);
    await tab.getByRole("button", { name: "Verify and continue" }).click();
    await expect(
      tab.getByRole("heading", { name: "The family journal" }),
    ).toBeVisible();
  }
  const suffix = String(Date.now()).slice(-6);
  await enter(page, "Test caregiver", "+919551" + suffix);
  // Hold each startup request so even a brief account-form flash is observable.
  let releaseConfig, releaseJournal;
  const configGate = new Promise(resolve => { releaseConfig = resolve; });
  const journalGate = new Promise(resolve => { releaseJournal = resolve; });
  await page.route("**/v1/family/config", async route => { await configGate; await route.continue(); }, { times: 1 });
  await page.route("**/v1/family?*", async route => { await journalGate; await route.continue(); }, { times: 1 });
  const configRequested = page.waitForRequest("**/v1/family/config");
  const journalRequested = page.waitForRequest("**/v1/family?*");
  await page.reload({ waitUntil: "domcontentloaded" });
  await configRequested;
  await expect(page.getByRole("status")).toHaveText("Opening your journal…");
  await expect(page.getByLabel("Mobile number")).toHaveCount(0);
  releaseConfig();
  await journalRequested;
  await expect(page.getByRole("status")).toHaveText("Opening your journal…");
  await expect(page.getByLabel("Mobile number")).toHaveCount(0);
  releaseJournal();
  await expect(page.getByRole("heading", { name: "The family journal" })).toBeVisible();
  for (const width of [320, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await expect(page.getByRole("heading", { name: "The family journal" })).toBeVisible();
    await expect(page.getByRole("button", { name: "Journal", exact: true })).toBeInViewport();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
  }
  await page.getByText("Add family member", { exact: true }).click();
  const apk = page.getByRole("link", { name: "Download the latest Sangi APK" });
  const latestApk = "https://github.com/prithidevghosh/sangi/releases/latest/download/Sangi.apk";
  await expect(page.getByAltText("Android app download QR code")).toBeVisible();
  await expect(apk).toBeVisible();
  await expect(apk).toHaveAttribute("href", latestApk);
  await page.getByLabel("Family member’s name").fill("Test elder");
  await page.getByLabel("Relationship to you").fill("Mother");
  await page.getByRole("button", { name: "Create pairing code" }).click();
  await expect(page.getByText("Join a family", { exact: true })).toBeVisible();
  await expect(apk).toHaveAttribute("href", latestApk);
  await expect(page.getByAltText("Pairing QR code")).toBeVisible();
  await expect(page.getByAltText("Android app download QR code")).toHaveCount(0);
  const code = (await page.locator(".code").innerText()).replace(
    /[^A-Z2-9]/g,
    "",
  );
  const preview = await request.post(api + "/invitation", {
    headers,
    data: { code },
  });
  expect((await preview.json()).family).toBe("Test caregiver");
  let member;
  if (android) {
    // The printed invite is passed directly to the QA phone. The browser observes
    // the WorkManager event through Firestore and the dashboard's normal refresh.
    await promisify(execFile)(process.env.PYTHON || "python3",
      ["../../tests/emulator_family.py", "--serial", android, "--code", code]);
    ({ member } = await (await request.get(api + "/device", { headers })).json());
  } else {
    const paired = await request.post(api + "/device", { headers, data: { code } });
    expect(paired.status()).toBe(200);
    ({ member } = await paired.json());
  }
  try {
    await expect(
      page.getByRole("heading", { name: "Family member connected" }),
    ).toBeVisible({ timeout: 15000 });
    await page.getByLabel("Close dialog").click();
    if (android) {
      await expect(page.getByText("Checked a message", { exact: true })).toHaveCount(1, { timeout: 30000 });
    }
    const event = {
      at: Math.floor(Date.now() / 1000),
      id: crypto.randomUUID(),
      kind: "message",
      member,
    };
    for (let attempt = 0; attempt < 2; attempt++)
      expect(
        (
          await request.post(api + "/activity", { headers, data: event })
        ).status(),
      ).toBe(200);
    await expect(page.getByText("Checked a shared message")).toHaveCount(1, {
      timeout: 15000,
    });
    const other = await browser.newPage();
    try {
      await enter(other, "Second caregiver", "+919552" + suffix, true);
      await expect(
        other.getByText("No activity shared for this day."),
      ).toBeVisible();
      await expect(other.getByText("Test elder")).toHaveCount(0);
    } finally {
      await other.close();
    }
    // Older dashboard builds crashed on sign-in when a linked phone shared
    // a newly introduced activity kind. Keep rendering the rest of the journal.
    await page.route("**/v1/family?*", async route => {
      const response = await route.fetch();
      const journal = await response.json();
      const at = Math.floor(Date.now() / 1000);
      if (at >= Number(new URL(route.request().url()).searchParams.get("start")) &&
          at < Number(new URL(route.request().url()).searchParams.get("end"))) {
        journal.events.unshift({ member, at, kind: "sangi", title: "Opened Sangi" },
          { member, at, kind: "future_activity" });
      }
      await route.fulfill({ response, json: journal });
    });
    await page.reload();
    await expect(page.getByText("Used Sangi", { exact: true })).toBeVisible();
    await expect(page.getByText("Opened Sangi", { exact: true })).toBeVisible();
    await expect(page.getByText("Checked a shared message")).toHaveCount(1);
    await page
      .getByRole("button", { name: "Test caregiver", exact: true })
      .click();
    await page.getByRole("button", { name: "Sign out", exact: true }).click();
    await expect(
      page.getByRole("heading", { name: "Sign in to Sangi" }),
    ).toBeVisible();
    await enter(page, "Test caregiver", "+919551" + suffix, false, true);
    await expect(page.getByText("Checked a shared message")).toHaveCount(1);
    await page.route("**/v1/family?*", async route => {
      const response = await route.fetch();
      const journal = await response.json();
      if (journal.events.length) {
        const at = journal.events[0].at;
        journal.events = [
          { at, member, kind: "ride", title: "Uber showed an assigned driver",
            details: { pickup: "Central Station", destination: "City Hospital", fare: "₹125" } },
          { at, member, kind: "youtube", title: "Played a video",
            details: { query: "evening music", title: "Evening Raga" } },
          { at, member, kind: "message", action: "sms_fraud", title: "Likely SMS scam", sms: "failed" },
        ];
      }
      await route.fulfill({ response, json: journal });
    });
    await page.reload();
    await expect(page.getByText("From · Central Station")).toBeVisible();
    await expect(page.getByText("To · City Hospital")).toBeVisible();
    await expect(page.getByText("Requested · evening music")).toBeVisible();
    await expect(page.getByText("Video · Evening Raga")).toBeVisible();
    await expect(page.locator(".entry-warning").getByText("Family SMS failed to send")).toBeVisible();
    await page.getByRole("button", { name: "Previous day" }).click();
    await expect(
      page.getByText("No activity shared for this day."),
    ).toBeVisible();
  } finally {
    await request.delete(api + "/device", { headers });
  }
  expect(
    (await request.post(api + "/device", { headers, data: { code } })).status(),
  ).toBe(404);
  expect(
    (
      await request.post(api + "/activity", {
        headers,
        data: { member, kind: "call", id: crypto.randomUUID(), at: 1 },
      })
    ).status(),
  ).toBe(409);
});
test.setTimeout(android ? 180000 : 90000);
