const REPORTS_PATH = "/api/v1/reportes";
const REPORT_PATH = /^\/api\/v1\/reportes\/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})$/;
const DEVICES_PATH = "/api/v1/dispositivos";
const AUTHORIZATION = /^Bearer ([A-Za-z0-9_-]{43})$/i;
const MAX_PENDING_DEVICES = 64;
const DEVICE_REQUEST_TTL_SECONDS = 15 * 60;
const MAX_BODY_BYTES = 16 * 1024;
const TYPES = new Set(["EMERGENCY", "THEFT", "ACCIDENT", "FIRE", "RISK", "OTHER"]);
const PRIORITIES = new Set(["LOW", "MEDIUM", "HIGH"]);
const FIELDS = [
  "type", "priority", "description", "occurredAtSeconds", "occurredAtNanos",
  "locationReference", "latitude", "longitude",
];
const COLUMNS = ["id", ...FIELDS].join(", ");
const ACTIVE_ACCESS = "SELECT workspace_id, 'legacy' AS role FROM access_tokens WHERE token_digest = ? "
  + "AND expires_at > ? AND revoked_at IS NULL UNION ALL "
  + "SELECT workspace_id, role FROM managed_devices WHERE token_digest = ? "
  + "AND role IS NOT NULL AND revoked_at IS NULL LIMIT 1";
const ACTIVE_WORKSPACE = "SELECT workspace_id FROM (" + ACTIVE_ACCESS + ") WHERE role IN ('legacy', ?)";
const REPORT_BY_ID = "SELECT " + COLUMNS + " FROM reports WHERE workspace_id = ("
  + ACTIVE_WORKSPACE + ") AND id = ?";
const RECENT_REPORTS = "SELECT " + COLUMNS + " FROM reports WHERE workspace_id = ("
  + ACTIVE_WORKSPACE + ") ORDER BY received_at_ns DESC, id LIMIT 50";
const INSERT_REPORT = "INSERT INTO reports (workspace_id, " + COLUMNS + ", received_at_ns) "
  + "SELECT workspace_id, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? * 1000000 FROM ("
  + ACTIVE_WORKSPACE + ") WHERE 1 ON CONFLICT (workspace_id, id) DO NOTHING RETURNING id";

const JSON_STRING = String.raw`"(?:[^"\\\u0000-\u001f]|\\["\\/bfnrt]|\\u[0-9a-fA-F]{4})*"`;
const JSON_INTEGER = "-?(?:0|[1-9][0-9]*)";
const JSON_NUMBER = JSON_INTEGER + "(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?";
const JSON_SPACE = "[ \\t\\r\\n]*";
const MEMBER = JSON_SPACE + "(" + JSON_STRING + ")" + JSON_SPACE + ":" + JSON_SPACE
  + "(" + JSON_STRING + "|" + JSON_NUMBER + "|true|false|null)" + JSON_SPACE + "([,}])";

class ApiError extends Error {
  constructor(status, code, headers = {}) {
    super(code);
    this.status = status;
    this.code = code;
    this.headers = headers;
  }
}

function invalidReport() {
  return new ApiError(400, "invalid_report");
}

function parsePayload(text) {
  const input = text.replace(/^[ \t\r\n]+|[ \t\r\n]+$/g, "");
  if (!input.startsWith("{")) throw invalidReport();
  const member = new RegExp(MEMBER, "y");
  const payload = Object.create(null);
  member.lastIndex = 1;

  // El contrato solo admite campos de primer nivel con valores simples.
  // Conservamos el literal numérico y rechazamos claves repetidas.
  for (let i = 0; i < FIELDS.length; i++) {
    const match = member.exec(input);
    if (match === null) throw invalidReport();
    const [, rawKey, rawValue, delimiter] = match;
    const key = JSON.parse(rawKey);
    if (!FIELDS.includes(key) || Object.hasOwn(payload, key)) throw invalidReport();
    if ((key === "occurredAtSeconds" || key === "occurredAtNanos")
        && !/^-?(?:0|[1-9][0-9]*)$/.test(rawValue)) throw invalidReport();

    payload[key] = JSON.parse(rawValue);
    if (delimiter === "}") {
      if (i !== FIELDS.length - 1 || member.lastIndex !== input.length) throw invalidReport();
      return payload;
    }
  }
  throw invalidReport();
}

async function readPayload(request) {
  const type = request.headers.get("Content-Type")?.split(";", 1)[0].trim().toLowerCase();
  if (type !== "application/json") throw new ApiError(415, "unsupported_media_type");
  const length = request.headers.get("Content-Length") ?? "";
  if (!/^[0-9]{1,10}$/.test(length)) throw invalidReport();
  const expectedBytes = Number(length);
  if (expectedBytes > MAX_BODY_BYTES) throw new ApiError(413, "payload_too_large");
  if (request.body === null) throw invalidReport();

  const reader = request.body.getReader();
  const buffer = new Uint8Array(expectedBytes);
  let readBytes = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (readBytes + value.length > expectedBytes) {
        await reader.cancel().catch(() => {});
        if (readBytes + value.length > MAX_BODY_BYTES) throw new ApiError(413, "payload_too_large");
        throw invalidReport();
      }
      buffer.set(value, readBytes);
      readBytes += value.length;
    }
  } catch (error) {
    if (error instanceof ApiError) throw error;
    throw invalidReport();
  } finally {
    reader.releaseLock();
  }
  if (readBytes !== expectedBytes) throw invalidReport();
  try {
    const text = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(buffer);
    return parsePayload(text);
  } catch {
    throw invalidReport();
  }
}

function cleanText(value) {
  if (typeof value !== "string") throw invalidReport();
  const normalized = value.replace(/^[\p{White_Space}\u001c-\u001f]+|[\p{White_Space}\u001c-\u001f]+$/gu, "");
  if (/^[\ufeff\ufffe]|[\u0000\ud800-\udfff]/u.test(normalized)) throw invalidReport();
  return normalized;
}

function coordinate(value, limit) {
  if (typeof value !== "number" || !Number.isFinite(value) || value < -limit || value > limit) {
    throw invalidReport();
  }
  return value || 0;
}

function normalize(payload, now) {
  if (!TYPES.has(payload.type) || !PRIORITIES.has(payload.priority)) throw invalidReport();
  const description = cleanText(payload.description);
  const reference = cleanText(payload.locationReference);
  const descriptionLength = Array.from(description).length;
  const referenceLength = Array.from(reference).length;
  if (descriptionLength < 10 || descriptionLength > 1000
      || (referenceLength !== 0 && (referenceLength < 5 || referenceLength > 200))) {
    throw invalidReport();
  }

  let { latitude, longitude } = payload;
  if (latitude === null && longitude === null) {
    if (!reference) throw invalidReport();
  } else {
    latitude = coordinate(latitude, 90);
    longitude = coordinate(longitude, 180);
  }

  const { occurredAtSeconds: seconds, occurredAtNanos: nanos } = payload;
  if (!Number.isSafeInteger(seconds) || seconds < 0
      || !Number.isSafeInteger(nanos) || nanos < 0 || nanos >= 1_000_000_000) throw invalidReport();
  const asNanos = BigInt(seconds) * 1_000_000_000n + BigInt(nanos);
  if (asNanos > (BigInt(now) + 60_000n) * 1_000_000n) throw invalidReport();

  return { ...payload, description, locationReference: reference, latitude, longitude };
}

function unauthorized() {
  return new ApiError(401, "unauthorized", { "WWW-Authenticate": "Bearer" });
}

function forbidden() {
  return new ApiError(403, "forbidden");
}

async function digestToken(authorization) {
  const match = AUTHORIZATION.exec(authorization ?? "");
  if (match === null) throw unauthorized();
  const encoded = new TextEncoder().encode(match[1]);
  const digest = await crypto.subtle.digest("SHA-256", encoded);
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

function response(status, payload, headers = {}) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      ...headers,
    },
  });
}

async function enrollDevice(request, db, allowNewRequests) {
  if (request.method !== "POST") {
    throw new ApiError(405, "method_not_allowed", { Allow: "POST" });
  }
  if (request.body !== null && request.headers.get("Content-Length") !== "0") {
    throw new ApiError(400, "invalid_request");
  }

  const digest = await digestToken(request.headers.get("Authorization"));
  const now = Math.floor(Date.now() / 1000);
  const cutoff = now - DEVICE_REQUEST_TTL_SECONDS;
  const lookup = db.prepare(
    "SELECT device_id, role, revoked_at FROM managed_devices WHERE token_digest = ? "
      + "AND (role IS NOT NULL OR revoked_at IS NOT NULL OR created_at > ?)",
  ).bind(digest, cutoff);
  let entry;
  if (allowNewRequests) {
    // A single D1 transaction frees expired slots and prevents a burst of
    // concurrent requests from exceeding the pending device budget.
    const results = await db.batch([
      db.prepare("DELETE FROM managed_devices WHERE role IS NULL AND revoked_at IS NULL AND created_at <= ?")
        .bind(cutoff),
      db.prepare(
        "INSERT INTO managed_devices (device_id, token_digest, created_at) "
          + "SELECT ?, ?, ? WHERE ("
          + "SELECT COUNT(*) FROM managed_devices WHERE role IS NULL AND revoked_at IS NULL"
          + ") < ? ON CONFLICT (token_digest) DO NOTHING",
      ).bind(crypto.randomUUID(), digest, now, MAX_PENDING_DEVICES),
      lookup,
    ]);
    if (results.some((result) => !result.success)) throw new ApiError(503, "storage_unavailable");
    entry = results[2].results[0];
  } else {
    entry = await lookup.first();
  }

  if (!entry && allowNewRequests) throw new ApiError(429, "enrollment_busy", { "Retry-After": "60" });
  if (!entry || entry.revoked_at !== null) throw forbidden();
  return entry.role === null
    ? response(202, { status: "pending", deviceId: entry.device_id })
    : response(200, { status: "active", role: entry.role });
}

async function handle(request, env) {
  const db = env.DB;
  let path;
  try {
    path = decodeURIComponent(new URL(request.url).pathname);
  } catch {
    throw new ApiError(404, "not_found");
  }
  if (path === DEVICES_PATH) return enrollDevice(request, db, env.ENROLLMENT_ENABLED === "true");
  const match = REPORT_PATH.exec(path);
  if (path !== REPORTS_PATH && match === null) throw new ApiError(404, "not_found");

  const method = request.method;
  const allowed = match === null ? ["GET"] : ["GET", "PUT"];
  if (!allowed.includes(method)) {
    throw new ApiError(405, "method_not_allowed", { Allow: allowed.join(", ") });
  }

  const rawPayload = method === "PUT" ? await readPayload(request) : null;
  const now = Date.now();
  const payload = rawPayload === null ? null : normalize(rawPayload, now);
  const digest = await digestToken(request.headers.get("Authorization"));
  const identity = [digest, Math.floor(now / 1000), digest];
  const requiredRole = method === "PUT" ? "sender" : "reader";
  const credentials = [...identity, requiredRole];
  const lookup = match === null
    ? db.prepare(RECENT_REPORTS).bind(...credentials)
    : db.prepare(REPORT_BY_ID).bind(...credentials, match[1]);
  const authorize = db.prepare(ACTIVE_ACCESS).bind(...identity);

  // D1 comprueba el rol y el espacio de la credencial en la misma transacción.
  const statements = [authorize];
  if (payload !== null) {
    statements.push(db.prepare(INSERT_REPORT).bind(
      match[1], ...FIELDS.map((field) => payload[field]), now, ...credentials,
    ));
  }
  statements.push(lookup);
  const results = await db.batch(statements);
  if (results.some((result) => !result.success)) throw new ApiError(503, "storage_unavailable");
  const grant = results[0].results[0];
  if (grant === undefined) throw unauthorized();
  if (grant.role !== "legacy" && grant.role !== requiredRole) throw forbidden();

  const records = results.at(-1).results;
  if (match === null) return response(200, { reports: records });
  const record = records[0];
  if (payload === null) {
    if (record === undefined) throw new ApiError(404, "not_found");
    return response(200, record);
  }

  if (record === undefined) throw new ApiError(503, "storage_unavailable");
  if (FIELDS.some((field) => record[field] !== payload[field])) {
    throw new ApiError(409, "report_conflict");
  }
  return response(results[1].results.length === 1 ? 201 : 200, record);
}

export default {
  async fetch(request, env) {
    try {
      return await handle(request, env);
    } catch (error) {
      if (error instanceof ApiError) return response(error.status, { error: error.code }, error.headers);
      return response(503, { error: "storage_unavailable" });
    }
  },
};
