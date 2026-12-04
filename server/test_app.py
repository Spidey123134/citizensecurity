import json
import sqlite3
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from socketserver import ThreadingMixIn
from threading import Thread
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener
from uuid import uuid4
from wsgiref.simple_server import WSGIServer, make_server

from server.__main__ import QuietHandler
from server.app import MAX_BODY_BYTES, REPORTS_PATH, create_app, issue_token, revoke_token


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

    def start_server(self):
        app = create_app(self.database)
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


if __name__ == "__main__":
    unittest.main()
