import assert from "node:assert/strict";
import { createHash, randomBytes, randomUUID } from "node:crypto";
import { mkdtemp, readFile, realpath, rm } from "node:fs/promises";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { basename, dirname, join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const { Miniflare } = require("miniflare");

const workerPath = fileURLToPath(new URL("./worker.mjs", import.meta.url));
const schemaPaths = ["0001_sync.sql", "0002_managed_devices.sql"]
    .map(name => new URL("./migrations/" + name, import.meta.url));
const reportsPath = "/api/v1/reportes";
const devicesPath = "/api/v1/dispositivos";
const report = {
    type: "RISK",
    priority: "MEDIUM",
    description: "Luminaria de prueba pendiente de revisión.",
    occurredAtSeconds: 1792346340,
    occurredAtNanos: 123456789,
    locationReference: "Referencia de prueba",
    latitude: 19.4326,
    longitude: -99.1332,
};

async function openDatabaseFixture(t, allowEnrollment = false) {
    const tempRoot = await realpath(tmpdir());
    const directory = await mkdtemp(join(tempRoot, "citizen-d1-test-"));
    const databaseId = randomUUID();
    let runtime;
    t.after(async () => {
        try {
            await runtime?.dispose();
        } finally {
            const resolved = await realpath(directory);
            assert.equal(dirname(resolved), tempRoot);
            assert.match(basename(resolved), /^citizen-d1-test-[a-zA-Z0-9]+$/);
            await rm(resolved, { recursive: true, force: true, maxRetries: 3 });
        }
    });

    async function start() {
        runtime = new Miniflare({
            resourcePersistencePath: directory,
            logRequests: false,
            workers: [{
                config: {
                    name: "citizensecurity-d1-test",
                    compatibilityDate: "2026-12-04",
                    env: {
                        DB: { type: "d1", id: databaseId },
                        ENROLLMENT_ENABLED: { type: "text", value: String(allowEnrollment) },
                    },
                    manifest: {
                        mainModule: "worker.mjs",
                        modules: {
                            "worker.mjs": { type: "esm", contents: await readFile(workerPath, "utf8") },
                        },
                    },
                },
            }],
        });
        await runtime.ready;
    }

    await start();
    const database = await runtime.getD1Database("DB");
    const migration = (await Promise.all(schemaPaths.map(path => readFile(path, "utf8")))).join("\n");
    const statements = migration.replace(/^\s*--[^\n]*\n/gm, "").split(";").map(row => row.trim()).filter(Boolean);
    assert.ok(statements.length);
    await database.batch(statements.map(statement => database.prepare(statement)));

    const now = Math.floor(Date.now() / 1000);
    const workspace = randomUUID();
    const otherWorkspace = randomUUID();
    const insert = database.prepare(
        "INSERT INTO access_tokens (token_id, workspace_id, token_digest, expires_at, revoked_at) VALUES (?, ?, ?, ?, ?)",
    );
    const tokens = {};
    await database.batch([
        ["sender", workspace, now + 3600, null],
        ["reader", workspace, now + 3600, null],
        ["other", otherWorkspace, now + 3600, null],
        ["expired", workspace, now - 1, null],
        ["revoked", workspace, now + 3600, now],
    ].map(([name, scope, expiration, revoked]) => {
        const token = randomBytes(32).toString("base64url");
        const digest = createHash("sha256").update(token, "ascii").digest("hex");
        tokens[name] = token;
        return insert.bind(randomUUID(), scope, digest, expiration, revoked);
    }));

    async function request(method, path, token, body) {
        const headers = new Headers();
        if (token) headers.set("Authorization", "Bearer " + token);
        if (body !== undefined) headers.set("Content-Type", "application/json");
        const response = await runtime.dispatchFetch(new URL(path, "https://citizen-d1.test"), {
            method,
            headers,
            body: body === undefined ? undefined : JSON.stringify(body),
        });
        assert.equal(response.headers.get("Cache-Control"), "no-store");
        if (response.status === 401) assert.equal(response.headers.get("WWW-Authenticate"), "Bearer");
        return [response.status, await response.json()];
    }

    return {
        tokens,
        workspace,
        otherWorkspace,
        request,
        async database() {
            return runtime.getD1Database("DB");
        },
        async restart(enrollmentEnabled = allowEnrollment) {
            await runtime.dispose();
            runtime = undefined;
            allowEnrollment = enrollmentEnabled;
            await start();
        },
    };
}

test("D1 rejects missing, unknown, expired and revoked access codes", async t => {
    const { request, tokens } = await openDatabaseFixture(t);
    for (const code of [undefined, randomBytes(32).toString("base64url"), tokens.expired, tokens.revoked]) {
        assert.deepEqual(await request("GET", reportsPath, code), [401, { error: "unauthorized" }]);
    }
    assert.deepEqual(await request("GET", reportsPath, tokens.reader), [200, { reports: [] }]);
});

test("D1 deduplicates one folio and isolates equal folios in separate workspaces", async t => {
    const { request, tokens } = await openDatabaseFixture(t);
    const id = randomUUID();
    const path = reportsPath + "/" + id;
    const expected = { id, ...report };
    const writes = await Promise.all(Array.from({ length: 4 }, () => request("PUT", path, tokens.sender, report)));
    assert.deepEqual(writes.map(([status]) => status).sort(), [200, 200, 200, 201]);
    for (const [, body] of writes) assert.deepEqual(body, expected);
    assert.deepEqual(await request("PUT", path, tokens.reader, report), [200, expected]);
    const changed = { ...report, description: "Descripción diferente para el mismo folio." };
    assert.deepEqual(await request("PUT", path, tokens.reader, changed), [409, { error: "report_conflict" }]);
    assert.deepEqual(await request("GET", path, tokens.other), [404, { error: "not_found" }]);
    assert.deepEqual(await request("GET", reportsPath, tokens.other), [200, { reports: [] }]);
    const other = { id, ...changed };
    assert.deepEqual(await request("PUT", path, tokens.other, changed), [201, other]);
    assert.deepEqual(await request("GET", reportsPath, tokens.other), [200, { reports: [other] }]);
    assert.deepEqual(await request("GET", path, tokens.reader), [200, expected]);
    assert.deepEqual(await request("GET", reportsPath, tokens.reader), [200, { reports: [expected] }]);
});

test("another device can read the same report from D1 after restarting the runtime", async t => {
    const fixture = await openDatabaseFixture(t);
    const { request, tokens } = fixture;
    const id = randomUUID();
    const path = reportsPath + "/" + id;
    const expected = { id, ...report };
    assert.notEqual(tokens.sender, tokens.reader);
    assert.deepEqual(await request("PUT", path, tokens.sender, report), [201, expected]);
    await fixture.restart();
    assert.deepEqual(await request("GET", path, tokens.reader), [200, expected]);
    assert.deepEqual(await request("GET", reportsPath, tokens.reader), [200, { reports: [expected] }]);
});

function deviceToken() {
    return randomBytes(32).toString("base64url");
}

function tokenDigest(token) {
    return createHash("sha256").update(token, "ascii").digest("hex");
}

function pendingDeviceId([httpStatus, body]) {
    assert.equal(httpStatus, 202);
    assert.deepEqual(Object.keys(body), ["status", "deviceId"]);
    assert.equal(body.status, "pending");
    assert.match(body.deviceId, /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/);
    return body.deviceId;
}

test("managed devices enroll, receive operator-assigned roles and sync only in their workspace", async t => {
    const fixture = await openDatabaseFixture(t, true);
    const { request, workspace, otherWorkspace } = fixture;
    const sender = deviceToken();
    const reader = deviceToken();
    const outsider = deviceToken();
    const path = reportsPath + "/" + randomUUID();

    assert.deepEqual(await request("POST", devicesPath, reader, { role: "reader" }),
        [400, { error: "invalid_request" }]);
    const deviceIds = new Map();
    for (const token of [sender, reader, outsider]) {
        deviceIds.set(token, pendingDeviceId(await request("POST", devicesPath, token)));
    }
    assert.equal(pendingDeviceId(await request("POST", devicesPath, sender)), deviceIds.get(sender));
    assert.deepEqual(await request("PUT", path, sender, report), [401, { error: "unauthorized" }]);
    assert.deepEqual(await request("GET", reportsPath, reader), [401, { error: "unauthorized" }]);

    const beforeApproval = await fixture.database();
    assert.equal(await beforeApproval.prepare("SELECT COUNT(*) AS count FROM managed_devices").first("count"), 3);
    const approve = beforeApproval.prepare("UPDATE managed_devices SET workspace_id = ?, role = ? WHERE device_id = ?");
    await beforeApproval.batch([
        approve.bind(workspace, "sender", deviceIds.get(sender)),
        approve.bind(workspace, "reader", deviceIds.get(reader)),
        approve.bind(otherWorkspace, "reader", deviceIds.get(outsider)),
    ]);
    await fixture.restart(false);
    assert.deepEqual(await request("POST", devicesPath, deviceToken()), [403, { error: "forbidden" }]);
    assert.deepEqual(await request("POST", devicesPath, sender), [200, { status: "active", role: "sender" }]);
    assert.deepEqual(await request("POST", devicesPath, reader), [200, { status: "active", role: "reader" }]);

    const expected = { id: path.split("/").at(-1), ...report };
    assert.deepEqual(await request("PUT", path, reader, report), [403, { error: "forbidden" }]);
    assert.deepEqual(await request("PUT", path, sender, report), [201, expected]);
    assert.deepEqual(await request("PUT", path, sender, report), [200, expected]);
    assert.deepEqual(await request("GET", reportsPath, sender), [403, { error: "forbidden" }]);
    assert.deepEqual(await request("GET", path, sender), [403, { error: "forbidden" }]);
    assert.deepEqual(await request("GET", reportsPath, outsider), [200, { reports: [] }]);
    assert.deepEqual(await request("GET", path, outsider), [404, { error: "not_found" }]);
    assert.deepEqual(await request("GET", reportsPath, reader), [200, { reports: [expected] }]);
    assert.deepEqual(await request("GET", path, reader), [200, expected]);

    const afterRead = await fixture.database();
    await afterRead.prepare("UPDATE managed_devices SET revoked_at = ? WHERE token_digest = ?")
        .bind(Math.floor(Date.now() / 1000), tokenDigest(reader)).run();
    assert.deepEqual(await request("POST", devicesPath, reader), [403, { error: "forbidden" }]);
    assert.deepEqual(await request("GET", path, reader), [401, { error: "unauthorized" }]);
});

test("D1 limits concurrent pending device requests and recovers expired slots", async t => {
    const fixture = await openDatabaseFixture(t, true);
    const { request } = fixture;
    const database = await fixture.database();
    const now = Math.floor(Date.now() / 1000);
    const register = database.prepare("INSERT INTO managed_devices (device_id, token_digest, created_at) VALUES (?, ?, ?)");
    const first = deviceToken();
    await database.batch([
        register.bind(randomUUID(), tokenDigest(first), now),
        ...Array.from({ length: 62 }, () => register.bind(randomUUID(), tokenDigest(deviceToken()), now)),
    ]);
    const newTokens = [deviceToken(), deviceToken()];
    const results = await Promise.all(newTokens.map(token => request("POST", devicesPath, token)));
    results.sort(([left], [right]) => left - right);
    pendingDeviceId(results[0]);
    assert.deepEqual(results[1], [429, { error: "enrollment_busy" }]);
    assert.equal(await database.prepare("SELECT COUNT(*) AS count FROM managed_devices").first("count"), 64);

    await database.prepare("UPDATE managed_devices SET created_at = ? WHERE token_digest = ?")
        .bind(now - 901, tokenDigest(first)).run();
    const renewed = pendingDeviceId(await request("POST", devicesPath, first));
    assert.equal(await database.prepare("SELECT COUNT(*) AS count FROM managed_devices").first("count"), 64);
    await fixture.restart(false);
    assert.equal(pendingDeviceId(await request("POST", devicesPath, first)), renewed);
});
