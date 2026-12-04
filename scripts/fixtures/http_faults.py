"""HTTP-only fault fixture. Rules are scoped by exact path; never modifies real services."""
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

rules = {}
calls = []
lock = threading.Lock()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def handle_request(self):
        path = self.path.split("?", 1)[0]
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        try:
            body = json.loads(raw) if raw else None
        except ValueError:
            body = None
        if path == "/health" and path not in rules:
            return self.reply(200, {"status": "ok"})
        if path == "/__rules" and self.command == "POST":
            with lock:
                rules[body["path"]] = body
            return self.reply(201, {"configured": body["path"]})
        if path == "/__calls":
            with lock:
                result = list(calls)
            return self.reply(200, result)
        with lock:
            calls.append({"method": self.command, "path": path, "body": body})
            rule = rules.get(path, {"status": 404, "body": {"error": "Fixture rule not configured", "path": path}}).copy()
        if rule.get("disconnect"):
            self.close_connection = True
            self.connection.close()
            return
        return self.reply(rule.get("status", 200), rule.get("body"))

    def reply(self, status, body):
        payload = json.dumps(body).encode() if body is not None else b""
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    do_GET = handle_request
    do_POST = handle_request
    do_PATCH = handle_request
    do_DELETE = handle_request


ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
