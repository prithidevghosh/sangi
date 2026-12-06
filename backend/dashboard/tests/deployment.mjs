// Run against a public deployment with: node tests/deployment.mjs https://sangi.help
import assert from "node:assert/strict";

const origin = new URL(process.argv[2]).origin;
const response = await fetch(new URL("/v1/family?start=0&end=10", origin), {
  redirect: "manual",
});
assert.equal(response.status, 401, "The journal must return its authentication response directly");
assert.match(response.headers.get("cache-control") ?? "", /no-store/);
assert.equal((await response.json()).detail, "Sign in first.");

const legacyEntry = await fetch(new URL("/family/", origin));
assert.equal(legacyEntry.status, 200);
assert.equal(legacyEntry.url, new URL("/", origin).href);
