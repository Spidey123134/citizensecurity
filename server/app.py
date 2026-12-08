"""Servidor de reportes académicos con SQLite y espacios privados."""

import hashlib
import json
import re
import secrets
import sqlite3
import time
from contextlib import closing
from http import HTTPStatus
from uuid import UUID, uuid4


REPORTS_PATH = "/api/v1/reportes"
DEVICES_PATH = "/api/v1/dispositivos"
MAX_BODY_BYTES = 16 * 1024
DEVICE_REQUEST_TTL = 15 * 60
MAX_PENDING_DEVICES = 64
DEVICE_ROLES = {"sender", "reader"}
TOKEN_FORMAT = re.compile(r"[A-Za-z0-9_-]{43}")
ID_FORMAT = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
REPORT_PATH = re.compile(rf"{REPORTS_PATH}/({ID_FORMAT})")
TYPES = {"EMERGENCY", "THEFT", "ACCIDENT", "FIRE", "RISK", "OTHER"}
PRIORITIES = {"LOW", "MEDIUM", "HIGH"}
COLUMNS = (
    "type", "priority", "description", "occurredAtSeconds", "occurredAtNanos",
    "locationReference", "latitude", "longitude",
)
SELECT_COLUMNS = "id, " + ", ".join(COLUMNS)

SCHEMA = """
CREATE TABLE IF NOT EXISTS access_tokens (
    token_id TEXT PRIMARY KEY,
    workspace_id TEXT NOT NULL,
    token_digest TEXT NOT NULL UNIQUE,
    expires_at INTEGER NOT NULL,
    revoked_at INTEGER
);
CREATE TABLE IF NOT EXISTS reports (
    workspace_id TEXT NOT NULL,
    id TEXT NOT NULL,
    type TEXT NOT NULL,
    priority TEXT NOT NULL,
    description TEXT NOT NULL,
    occurredAtSeconds INTEGER NOT NULL,
    occurredAtNanos INTEGER NOT NULL,
    locationReference TEXT NOT NULL,
    latitude REAL,
    longitude REAL,
    received_at_ns INTEGER NOT NULL,
    PRIMARY KEY (workspace_id, id)
);
CREATE INDEX IF NOT EXISTS reports_recent
    ON reports (workspace_id, received_at_ns DESC, id);
CREATE TABLE IF NOT EXISTS managed_devices (
    device_id TEXT PRIMARY KEY,
    token_digest TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL,
    workspace_id TEXT,
    role TEXT CHECK (role IN ('sender', 'reader')),
    revoked_at INTEGER,
    CHECK ((workspace_id IS NULL) = (role IS NULL))
);
CREATE INDEX IF NOT EXISTS managed_devices_pending
    ON managed_devices (created_at) WHERE role IS NULL AND revoked_at IS NULL;
"""


class ApiError(Exception):
    def __init__(self, status, code, headers=()):
        self.status = status
        self.code = code
        self.headers = headers


def connect(database):
    database_connection = sqlite3.connect(database, timeout=5)
    database_connection.row_factory = sqlite3.Row
    return database_connection


def initialize(database):
    with closing(connect(database)) as db, db:
        db.execute("PRAGMA journal_mode = WAL")
        db.executescript(SCHEMA)


def token_digest(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()


def issue_token(database, workspace, days):
    workspace = str(UUID(workspace))
    if not 1 <= days <= 365:
        raise ValueError("La vigencia debe ser de 1 a 365 días.")
    token_id = str(uuid4())
    token = secrets.token_urlsafe(32)
    expires_at = int(time.time()) + days * 86400
    with closing(connect(database)) as db, db:
        db.execute(
            "INSERT INTO access_tokens (token_id, workspace_id, token_digest, expires_at)"
            " VALUES (?, ?, ?, ?)",
            (token_id, workspace, token_digest(token), expires_at),
        )
    return {"tokenId": token_id, "workspace": workspace, "token": token, "expiresAt": expires_at}


def revoke_token(database, token_id):
    token_id = str(UUID(token_id))
    with closing(connect(database)) as db, db:
        count = db.execute(
            "UPDATE access_tokens SET revoked_at = ? WHERE token_id = ? AND revoked_at IS NULL",
            (int(time.time()), token_id),
        ).rowcount
    return count == 1


def list_pending_devices(database):
    cutoff = int(time.time()) - DEVICE_REQUEST_TTL
    with closing(connect(database)) as db:
        rows = db.execute(
            "SELECT device_id AS deviceId, created_at AS createdAt FROM managed_devices "
            "WHERE role IS NULL AND revoked_at IS NULL AND created_at > ? ORDER BY created_at, device_id",
            (cutoff,),
        )
        return [dict(row) for row in rows]


def approve_device(database, device_id, workspace, role):
    device_id, workspace = str(UUID(device_id)), str(UUID(workspace))
    if role not in DEVICE_ROLES:
        raise ValueError("Elige el permiso sender o reader.")
    cutoff = int(time.time()) - DEVICE_REQUEST_TTL
    with closing(connect(database)) as db, db:
        return db.execute(
            "UPDATE managed_devices SET workspace_id = ?, role = ? "
            "WHERE device_id = ? AND role IS NULL AND revoked_at IS NULL AND created_at > ?",
            (workspace, role, device_id, cutoff),
        ).rowcount == 1


def revoke_device(database, device_id):
    device_id = str(UUID(device_id))
    with closing(connect(database)) as db, db:
        return db.execute(
            "UPDATE managed_devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL",
            (int(time.time()), device_id),
        ).rowcount == 1


def credential_digest(environ):
    scheme, _, token = environ.get("HTTP_AUTHORIZATION", "").partition(" ")
    if scheme.lower() == "bearer" and TOKEN_FORMAT.fullmatch(token):
        return token_digest(token)
    raise ApiError(401, "unauthorized", (("WWW-Authenticate", "Bearer"),))


def authenticate(db, environ, method):
    digest = credential_digest(environ)
    entry = db.execute(
        "SELECT workspace_id FROM access_tokens "
        "WHERE token_digest = ? AND expires_at > ? AND revoked_at IS NULL",
        (digest, int(time.time())),
    ).fetchone()
    if entry is not None:
        return entry["workspace_id"]

    device = db.execute(
        "SELECT workspace_id, role FROM managed_devices "
        "WHERE token_digest = ? AND role IS NOT NULL AND revoked_at IS NULL",
        (digest,),
    ).fetchone()
    if device is None:
        raise ApiError(401, "unauthorized", (("WWW-Authenticate", "Bearer"),))
    required_role = "sender" if method == "PUT" else "reader"
    if device["role"] != required_role:
        raise ApiError(403, "forbidden")
    return device["workspace_id"]


def enroll_device(database, environ, enrollment_enabled):
    if environ.get("REQUEST_METHOD") != "POST":
        raise ApiError(405, "method_not_allowed", (("Allow", "POST"),))
    digest = credential_digest(environ)
    if environ.get("CONTENT_LENGTH") not in (None, "", "0"):
        raise ApiError(400, "invalid_request")
    now = int(time.time())
    with closing(connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        db.execute(
            "DELETE FROM managed_devices WHERE role IS NULL AND revoked_at IS NULL AND created_at <= ?",
            (now - DEVICE_REQUEST_TTL,),
        )
        device = db.execute(
            "SELECT device_id, role, revoked_at FROM managed_devices WHERE token_digest = ?",
            (digest,),
        ).fetchone()
        if device is not None:
            if device["revoked_at"] is not None:
                raise ApiError(403, "forbidden")
            if device["role"] is not None:
                return 200, {"status": "active", "role": device["role"]}
            return 202, {"status": "pending", "deviceId": device["device_id"]}

        if not enrollment_enabled:
            raise ApiError(403, "forbidden")
        if db.execute("SELECT 1 FROM access_tokens WHERE token_digest = ?", (digest,)).fetchone() is not None:
            raise ApiError(403, "forbidden")
        count = db.execute(
            "SELECT COUNT(*) FROM managed_devices WHERE role IS NULL AND revoked_at IS NULL",
        ).fetchone()[0]
        if count >= MAX_PENDING_DEVICES:
            raise ApiError(429, "enrollment_busy", (("Retry-After", "60"),))
        device_id = str(uuid4())
        db.execute(
            "INSERT INTO managed_devices (device_id, token_digest, created_at) VALUES (?, ?, ?)",
            (device_id, digest, now),
        )
        return 202, {"status": "pending", "deviceId": device_id}


def invalid_report():
    return ApiError(400, "invalid_report")


def read_payload(environ):
    media_type = environ.get("CONTENT_TYPE", "").split(";", 1)[0].strip().lower()
    if media_type != "application/json":
        raise ApiError(415, "unsupported_media_type")
    size = environ.get("CONTENT_LENGTH", "")
    if not re.fullmatch(r"[0-9]{1,10}", size):
        raise invalid_report()
    size = int(size)
    if size > MAX_BODY_BYTES:
        raise ApiError(413, "payload_too_large")
    body = environ["wsgi.input"].read(size)
    if len(body) != size:
        raise invalid_report()

    try:
        payload = json.loads(body.decode("utf-8"), object_pairs_hook=unique_fields)
    except (ValueError, RecursionError) as error:
        raise invalid_report() from error
    if not isinstance(payload, dict) or payload.keys() != set(COLUMNS):
        raise invalid_report()
    return payload


def unique_fields(pairs):
    fields = {}
    for key, value in pairs:
        if key in fields:
            raise ValueError("duplicate field")
        fields[key] = value
    return fields


def clean_text(value):
    if not isinstance(value, str):
        raise invalid_report()
    normalized = value.strip()
    if "\0" in normalized or normalized.startswith(("\ufeff", "\ufffe")):
        raise invalid_report()
    try:
        normalized.encode("utf-8")
    except UnicodeEncodeError as error:
        raise invalid_report() from error
    return normalized


def coordinate(value, limit):
    if type(value) not in (int, float) or not -limit <= value <= limit:
        raise invalid_report()
    return float(value) if value else 0.0


def normalize(payload):
    if not isinstance(payload["type"], str) or payload["type"] not in TYPES:
        raise invalid_report()
    if not isinstance(payload["priority"], str) or payload["priority"] not in PRIORITIES:
        raise invalid_report()
    description = clean_text(payload["description"])
    reference = clean_text(payload["locationReference"])
    if not 10 <= len(description) <= 1_000 or (reference and not 5 <= len(reference) <= 200):
        raise invalid_report()

    latitude, longitude = payload["latitude"], payload["longitude"]
    if latitude is None and longitude is None:
        if not reference:
            raise invalid_report()
    else:
        latitude, longitude = coordinate(latitude, 90), coordinate(longitude, 180)

    seconds, nanos = payload["occurredAtSeconds"], payload["occurredAtNanos"]
    if type(seconds) is not int or type(nanos) is not int or seconds < 0 or not 0 <= nanos < 10**9:
        raise invalid_report()
    if seconds * 10**9 + nanos > time.time_ns() + 60 * 10**9:
        raise invalid_report()

    return {
        **payload,
        "description": description,
        "locationReference": reference,
        "latitude": latitude,
        "longitude": longitude,
    }


def find_report(db, workspace, report_id):
    row = db.execute(
        f"SELECT {SELECT_COLUMNS} FROM reports WHERE workspace_id = ? AND id = ?",
        (workspace, report_id),
    ).fetchone()
    return dict(row) if row is not None else None


def save_report(db, workspace, report_id, payload):
    report = {"id": report_id, **payload}
    previous = find_report(db, workspace, report_id)
    if previous is not None:
        if previous != report:
            raise ApiError(409, "report_conflict")
        return 200, previous

    db.execute(
        f"INSERT INTO reports (workspace_id, {SELECT_COLUMNS}, received_at_ns) "
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        (workspace, report_id, *(payload[column] for column in COLUMNS), time.time_ns()),
    )
    return 201, report


def serve_request(database, environ, enrollment_enabled=False):
    path = environ.get("PATH_INFO")
    method = environ.get("REQUEST_METHOD")
    if path == DEVICES_PATH:
        return enroll_device(database, environ, enrollment_enabled)
    match = REPORT_PATH.fullmatch(path or "")
    if path != REPORTS_PATH and match is None:
        raise ApiError(404, "not_found")
    allowed = ("GET", "PUT") if match else ("GET",)
    if method not in allowed:
        raise ApiError(405, "method_not_allowed", (("Allow", ", ".join(allowed)),))

    # Leer el cuerpo antes del bloqueo de escritura mantiene corta la transacción.
    payload = normalize(read_payload(environ)) if method == "PUT" else None
    with closing(connect(database)) as db, db:
        db.execute("BEGIN IMMEDIATE" if method == "PUT" else "BEGIN")
        workspace = authenticate(db, environ, method)
        if method == "PUT":
            return save_report(db, workspace, match[1], payload)
        if match is not None:
            record = find_report(db, workspace, match[1])
            if record is None:
                raise ApiError(404, "not_found")
            return 200, record
        records = db.execute(
            f"SELECT {SELECT_COLUMNS} FROM reports WHERE workspace_id = ? "
            "ORDER BY received_at_ns DESC, id LIMIT 50",
            (workspace,),
        )
        return 200, {"reports": [dict(record) for record in records]}


def create_app(database, *, enrollment_enabled=False):
    initialize(database)

    def application(environ, start_response):
        headers = [
            ("Content-Type", "application/json; charset=utf-8"),
            ("Cache-Control", "no-store"),
            ("X-Content-Type-Options", "nosniff"),
        ]
        try:
            status, response = serve_request(database, environ, enrollment_enabled)
        except ApiError as error:
            status, response = error.status, {"error": error.code}
            headers.extend(error.headers)
        except sqlite3.Error:
            status, response = 503, {"error": "storage_unavailable"}
        content = json.dumps(response, ensure_ascii=False, allow_nan=False).encode("utf-8")
        headers.append(("Content-Length", str(len(content))))
        start_response(f"{status} {HTTPStatus(status).phrase}", headers)
        return [content]

    return application
