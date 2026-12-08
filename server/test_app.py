import json
import secrets
import sqlite3
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from socketserver import ThreadingMixIn
from threading import Thread
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener
from uuid import uuid4
from wsgiref.simple_server import WSGIServer, make_server

from server.__main__ import QuietHandler
from server.app import (
    DEVICES_PATH, MAX_BODY_BYTES, REPORTS_PATH, approve_device, create_app, issue_token,
    list_pending_devices, revoke_device, revoke_token,
)


REPORT = {
    "type": "RISK",
    "priority": "MEDIUM",
    "description": "Una luminaria de prueba necesita revisión.",
    "occurredAtSeconds": 1792346340,
    "occurredAtNanos": 123456789,
    "locationReference": "Referencia de aceptación",
    "latitude": 19.4326,
    "longitude": -99.1332,
}


class ThreadedServer(ThreadingMixIn, WSGIServer):
    pass


class ReportServiceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.database = Path(directory.name, "reports.sqlite")
        self.start_server()
        workspace = str(uuid4())
        self.first = issue_token(self.database, workspace, 30)
        self.second = issue_token(self.database, workspace, 30)
        self.other = issue_token(self.database, str(uuid4()), 30)
        self.id = str(uuid4())
        self.path = f"{REPORTS_PATH}/{self.id}"

    def start_server(self, enrollment=False):
        app = create_app(self.database, enrollment_enabled=enrollment)
        self.server = make_server(
            "127.0.0.1", 0, app, server_class=ThreadedServer, handler_class=QuietHandler,
        )
        self.thread = Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05})
        self.thread.start()
        self.addCleanup(self.stop_server, self.server, self.thread)

    @staticmethod
    def stop_server(server, thread):
        if thread.is_alive():
            server.shutdown()
            thread.join()
            server.server_close()

    def request(self, method, path, code=None, report=None, *, body=None, content_type="application/json"):
        headers = {"Content-Type": content_type}
        if code is not None:
            headers["Authorization"] = f"Bearer {code['token']}"
        if report is not None:
            body = json.dumps(report).encode("utf-8")
        request = Request(
            f"http://127.0.0.1:{self.server.server_port}{path}", data=body, headers=headers, method=method,
        )
        client = build_opener(ProxyHandler({}))
        try:
            result = client.open(request, timeout=8)
        except HTTPError as error:
            result = error
        with closing(result) as response:
            self.assertEqual(response.headers["Cache-Control"], "no-store")
            return response.status, json.load(response)

    def test_two_clients_retrieve_the_same_report_after_reopening_the_database(self):
        expected = {"id": self.id, **REPORT}
        self.assertNotEqual(self.first["token"], self.second["token"])
        self.assertEqual(self.request("PUT", self.path, self.first, REPORT), (201, expected))
        self.stop_server(self.server, self.thread)
        self.start_server()
        self.assertEqual(self.request("GET", self.path, self.second), (200, expected))
        self.assertEqual(self.request("GET", REPORTS_PATH, self.second), (200, {"reports": [expected]}))

    def test_same_id_and_payload_is_idempotent_and_different_payload_conflicts(self):
        expected = {"id": self.id, **REPORT}
        self.assertEqual(self.request("PUT", self.path, self.first, REPORT), (201, expected))
        self.assertEqual(self.request("PUT", self.path, self.second, REPORT), (200, expected))
        changed = {**REPORT, "description": "Contenido distinto para este mismo reporte."}
        self.assertEqual(self.request("PUT", self.path, self.first, changed), (409, {"error": "report_conflict"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, self.second), (200, {"reports": [expected]}))

    def test_workspace_scope_applies_to_folio_and_list(self):
        expected = {"id": self.id, **REPORT}
        self.assertEqual(self.request("PUT", self.path, self.first, REPORT), (201, expected))
        self.assertEqual(self.request("GET", self.path, self.other), (404, {"error": "not_found"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, self.other), (200, {"reports": []}))
        other_report = {**REPORT, "description": "Reporte aislado de otro espacio."}
        self.assertEqual(self.request("PUT", self.path, self.other, other_report)[0], 201)
        self.assertEqual(self.request("GET", self.path, self.first), (200, expected))

    def test_authentication_requires_valid_active_code(self):
        self.assertEqual(self.request("GET", REPORTS_PATH), (401, {"error": "unauthorized"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, {"token": "x" * 43})[0], 401)
        self.assertTrue(revoke_token(self.database, self.first["tokenId"]))
        self.assertEqual(self.request("GET", REPORTS_PATH, self.first)[0], 401)
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute("UPDATE access_tokens SET expires_at = 0 WHERE token_id = ?", (self.second["tokenId"],))
        self.assertEqual(self.request("PUT", self.path, self.second, REPORT)[0], 401)

    def test_database_keeps_only_token_digest(self):
        with closing(sqlite3.connect(self.database)) as db:
            row = db.execute("SELECT * FROM access_tokens WHERE token_id = ?", (self.first["tokenId"],)).fetchone()
        self.assertEqual(len(self.first["token"]), 43)
        self.assertEqual(len(row[2]), 64)
        self.assertNotIn(self.first["token"], row)

    def test_concurrent_saves_leave_one_report(self):
        with ThreadPoolExecutor(max_workers=4) as pool:
            calls = [pool.submit(self.request, "PUT", self.path, self.first, REPORT) for _ in range(8)]
        self.assertEqual(sorted(call.result()[0] for call in calls), [200] * 7 + [201])
        self.assertEqual(len(self.request("GET", REPORTS_PATH, self.second)[1]["reports"]), 1)

    def test_report_validation_and_request_bounds(self):
        for fields in (
            {"type": "UNKNOWN"},
            {"priority": []},
            {"description": "corto"},
            {"description": "Texto con carácter nulo \0"},
            {"description": "\ud800abcdefghi"},
            {"locationReference": "", "latitude": None, "longitude": None},
            {"latitude": None},
            {"latitude": True},
            {"latitude": float("nan")},
            {"longitude": 181},
            {"occurredAtSeconds": -1},
            {"occurredAtSeconds": True},
            {"occurredAtSeconds": 9_000_000_000},
            {"occurredAtNanos": 1_000_000_000},
            {"photo": "La foto es local"},
        ):
            with self.subTest(fields=fields):
                self.assertEqual(self.request("PUT", self.path, self.first, {**REPORT, **fields})[0], 400)
        self.assertEqual(self.request("PUT", self.path, self.first, body=b"{" + b" " * MAX_BODY_BYTES)[0], 413)
        self.assertEqual(self.request("PUT", self.path, self.first, body=b"{}",
                                      content_type="text/plain")[0], 415)
        duplicate = '{"type":"FIRE",' + json.dumps(REPORT)[1:]
        self.assertEqual(self.request("PUT", self.path, self.first, body=duplicate.encode())[0], 400)
        self.assertEqual(self.request("GET", REPORTS_PATH, self.first), (200, {"reports": []}))

    def test_recent_report_list_is_bounded(self):
        ids = [str(uuid4()) for _ in range(52)]
        for report_id in ids:
            self.assertEqual(self.request("PUT", f"{REPORTS_PATH}/{report_id}", self.first, REPORT)[0], 201)
        status, body = self.request("GET", REPORTS_PATH, self.second)
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in body["reports"]], ids[:1:-1])
        self.assertEqual(self.request("GET", f"{REPORTS_PATH}/{ids[0]}", self.second)[0], 200)

    def open_enrollment(self):
        self.stop_server(self.server, self.thread)
        self.start_server(enrollment=True)

    def approve_new_installation(self, role, workspace):
        credential = {"token": secrets.token_urlsafe(32)}
        status, body = self.request("POST", DEVICES_PATH, credential)
        requests = list_pending_devices(self.database)
        self.assertEqual(len(requests), 1)
        self.assertEqual((status, body), (202, {"status": "pending", "deviceId": requests[0]["deviceId"]}))
        self.assertTrue(approve_device(self.database, requests[0]["deviceId"], workspace, role))
        return credential, requests[0]["deviceId"]

    def test_approved_installations_sync_with_roles_and_workspace_isolation(self):
        self.open_enrollment()
        workspace = str(uuid4())
        sender, _ = self.approve_new_installation("sender", workspace)
        reader, _ = self.approve_new_installation("reader", workspace)
        outsider, _ = self.approve_new_installation("reader", str(uuid4()))
        expected = {"id": self.id, **REPORT}

        self.assertEqual(self.request("POST", DEVICES_PATH, sender), (200, {"status": "active", "role": "sender"}))
        self.assertEqual(self.request("PUT", self.path, sender, REPORT), (201, expected))
        self.assertEqual(self.request("PUT", self.path, sender, REPORT), (200, expected))
        self.assertEqual(self.request("GET", REPORTS_PATH, sender), (403, {"error": "forbidden"}))

        self.stop_server(self.server, self.thread)
        self.start_server()
        self.assertEqual(self.request("POST", DEVICES_PATH, reader), (200, {"status": "active", "role": "reader"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, reader), (200, {"reports": [expected]}))
        self.assertEqual(self.request("GET", self.path, reader), (200, expected))
        self.assertEqual(self.request("PUT", self.path, reader, REPORT), (403, {"error": "forbidden"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, outsider), (200, {"reports": []}))
        self.assertEqual(self.request("GET", self.path, outsider), (404, {"error": "not_found"}))

    def test_enrollment_is_opt_in_requires_empty_request_and_keeps_only_the_digest(self):
        installation = {"token": secrets.token_urlsafe(32)}
        self.assertEqual(self.request("POST", DEVICES_PATH, installation), (403, {"error": "forbidden"}))
        self.assertEqual(list_pending_devices(self.database), [])
        self.open_enrollment()
        self.assertEqual(self.request("GET", DEVICES_PATH, installation)[0], 405)
        self.assertEqual(self.request("POST", DEVICES_PATH)[0], 401)
        self.assertEqual(self.request("POST", DEVICES_PATH, installation, body=b"{}"), (400, {"error": "invalid_request"}))
        self.assertEqual(self.request("POST", DEVICES_PATH, self.first), (403, {"error": "forbidden"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, self.first), (200, {"reports": []}))
        with ThreadPoolExecutor(max_workers=4) as pool:
            requests = [pool.submit(self.request, "POST", DEVICES_PATH, installation) for _ in range(6)]
        results = [request.result() for request in requests]
        self.assertEqual(self.request("PUT", self.path, installation, REPORT)[0], 401)
        self.assertEqual(self.request("GET", REPORTS_PATH, installation)[0], 401)
        pending = list_pending_devices(self.database)
        self.assertEqual(len(pending), 1)
        self.assertEqual(results, [(202, {"status": "pending", "deviceId": pending[0]["deviceId"]})] * 6)
        with closing(sqlite3.connect(self.database)) as db:
            devices = db.execute("SELECT token_digest FROM managed_devices").fetchall()
        self.assertEqual(len(devices), 1)
        self.assertEqual(len(devices[0][0]), 64)
        self.assertNotEqual(devices[0][0], installation["token"])

    def test_device_revocation_cannot_be_bypassed_by_enrolling_again(self):
        self.open_enrollment()
        reader, device_id = self.approve_new_installation("reader", str(uuid4()))
        self.assertTrue(revoke_device(self.database, device_id))
        self.assertFalse(revoke_device(self.database, device_id))
        self.assertFalse(approve_device(self.database, device_id, str(uuid4()), "reader"))
        self.assertEqual(self.request("POST", DEVICES_PATH, reader), (403, {"error": "forbidden"}))
        self.assertEqual(self.request("GET", REPORTS_PATH, reader), (401, {"error": "unauthorized"}))

    def test_concurrent_enrollment_caps_pending_requests_and_expiry_frees_space(self):
        self.open_enrollment()
        credentials = [{"token": secrets.token_urlsafe(32)} for _ in range(6)]
        with patch("server.app.MAX_PENDING_DEVICES", 2):
            with ThreadPoolExecutor(max_workers=4) as pool:
                calls = [pool.submit(self.request, "POST", DEVICES_PATH, code) for code in credentials]
            self.assertEqual(sorted(call.result()[0] for call in calls), [202, 202, 429, 429, 429, 429])
            saved = list_pending_devices(self.database)
            self.assertEqual(len(saved), 2)
            with closing(sqlite3.connect(self.database)) as db, db:
                db.execute("UPDATE managed_devices SET created_at = 0 WHERE device_id = ?", (saved[0]["deviceId"],))
            self.assertFalse(approve_device(self.database, saved[0]["deviceId"], str(uuid4()), "sender"))
            replacement = {"token": secrets.token_urlsafe(32)}
            status, body = self.request("POST", DEVICES_PATH, replacement)
            new_devices = list_pending_devices(self.database)
            self.assertEqual(status, 202)
            self.assertEqual(body["status"], "pending")
            self.assertEqual(len(new_devices), 2)
            self.assertNotIn(saved[0]["deviceId"], [device["deviceId"] for device in new_devices])
            self.assertIn(body["deviceId"], [device["deviceId"] for device in new_devices])


if __name__ == "__main__":
    unittest.main()
