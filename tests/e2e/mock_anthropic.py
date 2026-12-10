# Mock of the Anthropic Messages streaming API for end-to-end tests.
import json, sys, time
from http.server import BaseHTTPRequestHandler, HTTPServer
LOG = sys.argv[2]
FIXES = {"i has": "I have", "a apple": "an apple", "teh": "the", "dont": "don't", "recieve": "receive"}
class H(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["content-length"])))
        with open(LOG, "a") as f:
            f.write(json.dumps({"headers": {k.lower(): v for k, v in self.headers.items() if k.lower() != "x-api-key"},
                                "has_key": bool(self.headers.get("x-api-key")), "body": body}) + "\n")
        text = body["messages"][0]["content"].split("<text>\n", 1)[1].rsplit("\n</text>", 1)[0]
        out = text
        for a, b in FIXES.items():
            out = out.replace(a, b)
        out = out[0].upper() + out[1:]
        if not out.endswith("."):
            out += "."
        self.send_response(200)
        self.send_header("content-type", "text/event-stream")
        self.end_headers()
        def ev(name, data):
            self.wfile.write(f"event: {name}\ndata: {json.dumps(data)}\n\n".encode()); self.wfile.flush()
        ev("message_start", {"type": "message_start", "message": {"id": "msg_test"}})
        ev("content_block_start", {"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}})
        for i in range(0, len(out), 6):
            ev("content_block_delta", {"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": out[i:i+6]}})
            time.sleep(0.03)
        ev("message_delta", {"type": "message_delta", "delta": {"stop_reason": "end_turn"}})
        ev("message_stop", {"type": "message_stop"})
    def log_message(self, *a): pass
HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
