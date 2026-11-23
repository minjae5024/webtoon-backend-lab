import json
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

from datagen import clova, texts


class FakeClova:
    """CLOVA Studio Chat Completions v3 응답 형식을 흉내 내는 로컬 서버."""

    def __init__(self, replies):
        self.replies = list(replies)  # (HTTP 상태, 본문 문자열 또는 dict)
        self.requests = []
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                # HTTP 헤더 이름은 대소문자를 구분하지 않으므로 소문자로 맞춰 둔다
                headers = {k.lower(): v for k, v in self.headers.items()}
                fake.requests.append({"path": self.path, "headers": headers, "body": json.loads(body)})
                status, payload = fake.replies.pop(0)
                data = json.dumps(payload).encode() if isinstance(payload, dict) else payload.encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                if status == 429:
                    self.send_header("Retry-After", "0")
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *args):
                pass

        self.server = HTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.server.server_port}"

    def close(self):
        self.server.shutdown()
        self.server.server_close()


def ok(content: str, prompt_tokens=100, completion_tokens=50) -> dict:
    return {"status": {"code": "20000", "message": "OK"},
            "result": {"message": {"role": "assistant", "content": content},
                       "usage": {"promptTokens": prompt_tokens, "completionTokens": completion_tokens}}}


def client(fake: FakeClova) -> clova.ClovaClient:
    return clova.ClovaClient("test-key", base_url=fake.url, min_interval=0, max_retries=2, sleep=lambda s: None)


class ClovaClientTest(unittest.TestCase):
    def setUp(self):
        self._fakes = []

    def tearDown(self):
        for f in self._fakes:
            f.close()

    def fake(self, *replies) -> FakeClova:
        f = FakeClova(replies)
        self._fakes.append(f)
        return f

    def test_sends_v3_request_with_auth_and_request_id(self):
        fake = self.fake((200, ok("안녕")))
        self.assertEqual(client(fake).chat("질문", max_tokens=100), "안녕")
        req = fake.requests[0]
        self.assertEqual(req["path"], "/v3/chat-completions/HCX-DASH-002")
        self.assertEqual(req["headers"]["authorization"], "Bearer test-key")
        self.assertTrue(req["headers"]["x-ncp-clovastudio-request-id"])
        self.assertEqual([m["role"] for m in req["body"]["messages"]], ["system", "user"])
        self.assertEqual(req["body"]["maxTokens"], 100)

    def test_retries_rate_limit_then_succeeds_and_counts_usage(self):
        fake = self.fake((429, {"status": {"code": "42901"}}), (200, ok("됐다", 10, 5)))
        c = client(fake)
        self.assertEqual(c.chat("질문", max_tokens=10), "됐다")
        self.assertEqual(len(fake.requests), 2)
        self.assertEqual((c.usage.calls, c.usage.prompt_tokens, c.usage.completion_tokens), (1, 10, 5))

    def test_gives_up_after_max_retries(self):
        fake = self.fake(*[(503, "busy")] * 3)
        with self.assertRaises(clova.ClovaError):
            client(fake).chat("질문", max_tokens=10)
        self.assertEqual(len(fake.requests), 3)

    def test_does_not_retry_client_errors(self):
        fake = self.fake((401, {"status": {"code": "40100"}}))
        with self.assertRaises(clova.ClovaError):
            client(fake).chat("질문", max_tokens=10)
        self.assertEqual(len(fake.requests), 1)

    def test_requires_api_key(self):
        with self.assertRaises(clova.ClovaError):
            clova.ClovaClient("")

    def test_make_series_appends_only_valid_unique_items(self):
        synopsis = ("바닷가 마을의 작은 서점에서 시작되는 이야기. 오래된 편지가 두 사람을 다시 이어 준다. "
                    "파도 소리처럼 잔잔하고 아련한 분위기의 로맨스.")
        lines = "\n".join([
            json.dumps({"title": "바다 서점", "synopsis": synopsis}, ensure_ascii=False),
            json.dumps({"title": "바다 서점", "synopsis": synopsis}, ensure_ascii=False),  # 중복
            json.dumps({"title": "짧음", "synopsis": "너무 짧다"}, ensure_ascii=False),  # 소개가 짧다
            "이건 JSON이 아니다",
        ])
        fake = self.fake((200, ok(lines)))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "series.jsonl"
            plan = clova.Plan("series", {"로맨스": 2}, calls=1, estimated_tokens=0)
            made = clova.make_series(client(fake), plan, path=path, max_calls=1, log=lambda m: None)
            rows = texts.read_jsonl(path)
        self.assertEqual(made, 1)
        self.assertEqual([r["title"] for r in rows], ["바다 서점"])
        self.assertEqual(rows[0]["genre"], "로맨스")


class ParseTest(unittest.TestCase):
    def test_accepts_objects_spread_over_lines(self):
        """HCX-DASH-002가 실제로 돌려준 형태: 코드 블록 안팎에 여러 줄로 나뉜 객체."""
        content = '```json\n{\n    "title":"가",\n    "synopsis":"나"\n}\n``` \n{   \n     "title":"다"\n }\n```'
        self.assertEqual([o["title"] for o in clova.parse_json_lines(content)], ["가", "다"])

    def test_skips_broken_object_and_keeps_the_rest(self):
        self.assertEqual(clova.parse_json_lines('{"text": "a", } {"text": "b"}'), [{"text": "b"}])

    def test_accepts_numbered_lines_code_fence_and_array(self):
        self.assertEqual(len(clova.parse_json_lines('```json\n1. {"text": "a"}\n2. {"text": "b"},\n```')), 2)
        self.assertEqual(len(clova.parse_json_lines('[{"text": "a"}, {"text": "b"}]')), 2)
        self.assertEqual(clova.parse_json_lines("설명만 있고 JSON은 없다"), [])


class PlanTest(unittest.TestCase):
    def test_plan_skips_what_is_already_stored(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "comments.jsonl"
            texts.append_jsonl(path, [{"label": "ad", "text": f"광고 {i}"} for i in range(20)])
            plan = clova.comment_plan({"normal": 40, "ad": 20}, path)
        self.assertEqual(plan.to_make, {"normal": 40, "ad": 0})
        self.assertEqual(plan.calls, 2)


if __name__ == "__main__":
    unittest.main()
