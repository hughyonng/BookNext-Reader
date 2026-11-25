#!/usr/bin/env python3
"""
假的 OpenAI 兼容服务（只给虚拟手机测试用，不花真实额度）：
  GET  /v1/models            → fake-model、fake-mini
  POST /v1/chat/completions  → 按固定节奏一段一段返回（stream=true 时用 SSE），用来验证「边生成边显示」
Key 必须是 test-key，否则 401（验证中文错误信息）。
请求次数记在 COUNTS 里，测试脚本据此判断「第二次走了缓存，没有再请求」。
"""
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

KEY = "test-key"
PORT = 8765
COUNTS = {"models": 0, "chat": 0, "explain": 0, "translate": 0, "lookup": 0, "followup": 0, "test": 0, "unauthorized": 0}
DELAY = 0.35


def reply_for(messages):
    sys_text = " ".join(m.get("content", "") for m in messages if m.get("role") == "system")
    users = [m.get("content", "") for m in messages if m.get("role") == "user"]
    last = users[-1] if users else ""
    if "专业翻译" in sys_text:
        return "translate", ["【译文】", "This is ", "the fake ", "translation."]
    if "解释下面这个词" in last:
        return "lookup", ["【查词】", "tiān xià\n", "**在这句话里的意思**：", "假的释义。\n", "- 义项一\n- 义项二\n", "**例句**：示例。"]
    if "请只回复" in last:
        return "test", ["好"]
    if len(users) > 1:
        if "通俗" in last:
            return "followup", ["更简单的说法：", "这是给中学生听的", "解释。", "【完】"]
        return "followup", ["追问回答：", "收到你的问题。", "【完】"]
    return "explain", ["**字面意思**：", "这是假的 AI ", "解读，", "用来测试", "边生成", "边显示。", "\n- 在上下文里的含义：", "示例。", "\n- 背景：", "没有。", "\n【完】"]


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def auth_ok(self):
        if self.headers.get("Authorization", "") != "Bearer " + KEY:
            COUNTS["unauthorized"] += 1
            body = json.dumps({"error": {"message": "Invalid API key", "type": "invalid_request_error"}}).encode()
            self.send_response(401)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return False
        return True

    def do_GET(self):
        if self.path.rstrip("/").endswith("/models"):
            if not self.auth_ok():
                return
            COUNTS["models"] += 1
            body = json.dumps({"object": "list", "data": [{"id": "fake-model"}, {"id": "fake-mini"}]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(404)
            self.end_headers()

    def do_POST(self):
        n = int(self.headers.get("Content-Length", "0") or 0)
        raw = self.rfile.read(n) if n else b"{}"
        if not self.path.rstrip("/").endswith("/chat/completions"):
            self.send_response(404)
            self.end_headers()
            return
        if not self.auth_ok():
            return
        req = json.loads(raw or b"{}")
        kind, parts = reply_for(req.get("messages", []))
        COUNTS["chat"] += 1
        COUNTS[kind] = COUNTS.get(kind, 0) + 1
        if not req.get("stream"):
            body = json.dumps({"id": "x", "object": "chat.completion", "model": req.get("model"),
                               "choices": [{"index": 0, "message": {"role": "assistant", "content": "".join(parts)}, "finish_reason": "stop"}]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        try:
            for p in parts:
                chunk = {"id": "x", "object": "chat.completion.chunk", "choices": [{"index": 0, "delta": {"content": p}, "finish_reason": None}]}
                self.wfile.write(("data: " + json.dumps(chunk, ensure_ascii=False) + "\n\n").encode())
                self.wfile.flush()
                time.sleep(DELAY)
            self.wfile.write(b'data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}\n\n')
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            pass


def start(port=PORT):
    srv = ThreadingHTTPServer(("0.0.0.0", port), H)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return srv


if __name__ == "__main__":
    start()
    print("fake AI on", PORT)
    while True:
        time.sleep(60)
