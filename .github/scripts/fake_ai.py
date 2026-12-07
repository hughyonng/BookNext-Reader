#!/usr/bin/env python3
"""
假的 OpenAI 兼容服务（只给虚拟手机测试用，不花真实额度）：
  GET  /v1/models            → fake-model、fake-mini
  POST /v1/chat/completions  → 按固定节奏一段一段返回（stream=true 时用 SSE），用来验证「边生成边显示」
Key 必须是 test-key，否则 401（验证中文错误信息）。
请求次数记在 COUNTS 里，测试脚本据此判断「第二次走了缓存，没有再请求」。
"""
import json
import os
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

KEY = "test-key"
ALLOW_NO_KEY = os.environ.get("FAKE_AI_ALLOW_NO_KEY", "") == "1"
PORT = 8765
COUNTS = {"models": 0, "chat": 0, "explain": 0, "translate": 0, "lookup": 0, "followup": 0, "test": 0, "askbook": 0, "tool": 0, "unauthorized": 0}
DELAY = 0.35
# 每种请求最后一次的模型名和全部提示词（测试脚本用来核对「翻译单独用的模型」「自定义解读要求」「简要 / 详细」有没有生效）
LAST = {}


FOLLOW = ["\n【追问】", "\n- 假追问一？", "\n- 假追问二？", "\n- 假追问三？"]


def reply_for(messages):
    sys_text = " ".join(m.get("content", "") for m in messages if m.get("role") == "system")
    users = [m.get("content", "") for m in messages if m.get("role") == "user"]
    last = users[-1] if users else ""
    if "<CHAPTERS>" in last:
        chapters = re.findall(r'<SOURCE id="(\d+)"[^>]*>(.*?)</SOURCE>', last, re.S)
        out = ["<BLOCK_SUMMARY>测试章节中，林风与张师兄推进了故事。</BLOCK_SUMMARY>"]
        for chapter_id, text in chapters:
            plain = re.sub(r"\s+", " ", text).strip()
            quote = plain[:min(18, len(plain))] or "示例"
            out.append(
                f'<CH id="{chapter_id}">'
                f'<SUMMARY evidence="{quote}">第{int(chapter_id) + 1}章测试摘要。</SUMMARY>'
                f'<EVENT evidence="{quote}" participants="林风|张师兄" type="explicit" confidence="high">'
                f'林风与张师兄出现在第{int(chapter_id) + 1}章。</EVENT>'
                f'<CHAR name="林风" role="测试主角" evidence="{quote}" type="explicit" confidence="high"/>'
                f'<CHAR name="张师兄" role="测试同伴" evidence="{quote}" type="explicit" confidence="high"/>'
                f'</CH>'
            )
        return "knowledge", out
    if "专业翻译" in sys_text:
        return "translate", ["【译文】", "This is ", "the fake ", "translation."]
    if "解释下面这个词" in last:
        return "lookup", ["【查词】", "tiān xià\n", "**在这句话里的意思**：", "假的释义。\n", "- 义项一\n- 义项二\n", "**例句**：示例。"]
    if "请只回复" in last:
        return "test", ["好"]
    # 问这本书：带编号的原文摘录 → 回答里标出处 [1]
    if "【原文摘录】" in last:
        return "askbook", ["根据书里的描写，", "答案在这里 [1]。", "\n另见 [2]。", "【问书完】"]
    # 章节工具
    if "本章要点" in last:
        return "tool", ["**一句话**：假的本章概括。\n", "- 要点一\n", "- 要点二\n", "【工具完】"]
    if "前情提要" in last:
        return "tool", ["前情提要：", "假的来龙去脉。", "上次读到开篇。", "【工具完】"]
    if "主要人物" in last:
        return "tool", ["| 人物 | 身份 / 特点 | 和其他人的关系 |\n", "|---|---|---|\n", "| 假人物 | 主角 | 和乙是朋友 |\n", "关系说明。【工具完】"]
    if len(users) > 1:
        if "通俗" in last:
            return "followup", ["更简单的说法：", "这是给中学生听的", "解释。", "【完】"] + FOLLOW
        return "followup", ["追问回答：", "收到你的问题。", "【完】"] + FOLLOW
    # AI 解读（完整版格式）：一句话 + 分角度展开 + 追问建议
    return "explain", ["**一句话**：", "这是假的一句话结论。", "\n\n**字面意思**：", "这是假的 AI ", "解读，", "用来测试", "边生成",
                       "边显示。", "\n- 在上下文里的含义：", "示例。", "\n- 背景：", "没有。", "\n【完】"] + FOLLOW


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def auth_ok(self):
        if ALLOW_NO_KEY and not self.headers.get("Authorization"):
            return True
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
        if self.path.rstrip("/").endswith("/debug"):
            body = json.dumps({"counts": COUNTS, "last": LAST}, ensure_ascii=False).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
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
        LAST[kind] = {"model": req.get("model"), "text": "\n".join(m.get("content", "") for m in req.get("messages", []))}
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
    # 本机测试（本机测试.bat）只需要 127.0.0.1（adb reverse），免得 Windows 防火墙弹窗；GitHub 上照旧 0.0.0.0
    srv = ThreadingHTTPServer((os.environ.get("FAKE_AI_HOST", "0.0.0.0"), port), H)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return srv


if __name__ == "__main__":
    start()
    print("fake AI on", PORT)
    while True:
        time.sleep(60)
