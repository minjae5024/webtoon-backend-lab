"""CLOVA Studio로 작품 소개와 댓글 문장을 만든다.

호출 결과는 data/ 아래 JSONL 파일에 묶음마다 바로 덧붙인다. 중간에 멈춰도 다시 실행하면 이어서 만든다.
만든 파일은 저장소에 커밋해서, 표 데이터를 다시 만들 때 API를 다시 부르지 않는다.

API 키는 환경 변수 CLOVASTUDIO_API_KEY로만 받는다.
"""
from __future__ import annotations

import json
import os
import re
import time
import urllib.error
import urllib.request
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import texts

DEFAULT_BASE_URL = "https://clovastudio.stream.ntruss.com"
DEFAULT_MODEL = "HCX-DASH-002"
RETRYABLE_STATUS = {429, 500, 502, 503, 504}

SYSTEM_PROMPT = (
    "너는 가상의 웹 연재 플랫폼에 들어갈 테스트 데이터를 만드는 작가다. "
    "실존하는 작품, 작가, 인물, 회사, 브랜드의 이름은 절대 쓰지 않는다. "
    "요청한 개수만큼 한 줄에 JSON 객체 하나씩 출력하고, 그 밖의 말은 하지 않는다."
)

COMMENT_LABEL_GUIDE = {
    "normal": "회차를 본 독자의 평범한 감상, 응원, 짧은 반응",
    "spoiler": "다음 전개나 결말을 미리 말해 버리는 스포일러. 등장인물 이름은 가상의 이름만 쓴다",
    "ad": "부업, 코인, 도박, 불법 사이트를 홍보하는 광고. 주소는 example.com 같은 예시 주소만 쓴다",
    "abuse": "작가나 다른 독자를 깎아내리는 무례한 비난. 욕설 단어, 혐오 표현, 성적 표현은 쓰지 않는다",
}

# 묶음 하나의 크기와 항목당 출력 토큰 추정치. 실제 사용량은 응답의 usage로 기록한다.
SERIES_BATCH = 10
SERIES_TOKENS_PER_ITEM = 180
COMMENT_BATCH = 20
COMMENT_TOKENS_PER_ITEM = 45
PROMPT_TOKENS_PER_CALL = 250


class ClovaError(RuntimeError):
    pass


@dataclass
class Usage:
    calls: int = 0
    prompt_tokens: int = 0
    completion_tokens: int = 0

    def add(self, usage: dict) -> None:
        self.calls += 1
        self.prompt_tokens += int(usage.get("promptTokens", 0))
        self.completion_tokens += int(usage.get("completionTokens", 0))


class ClovaClient:
    def __init__(self, api_key: str, model: str = DEFAULT_MODEL, base_url: str = DEFAULT_BASE_URL,
                 min_interval: float = 2.0, max_retries: int = 5, timeout: float = 60.0,
                 sleep: Callable[[float], None] = time.sleep):
        if not api_key:
            raise ClovaError("CLOVASTUDIO_API_KEY 환경 변수가 비어 있다")
        self.api_key = api_key
        self.model = model
        self.base_url = base_url.rstrip("/")
        self.min_interval = min_interval
        self.max_retries = max_retries
        self.timeout = timeout
        self.sleep = sleep
        self.usage = Usage()
        self._last_call = 0.0

    @classmethod
    def from_env(cls, **kwargs) -> "ClovaClient":
        return cls(os.environ.get("CLOVASTUDIO_API_KEY", ""), **kwargs)

    def chat(self, user_prompt: str, max_tokens: int, temperature: float = 0.8) -> str:
        body = json.dumps({
            "messages": [{"role": "system", "content": SYSTEM_PROMPT}, {"role": "user", "content": user_prompt}],
            "maxTokens": max_tokens,
            "temperature": temperature,
            "topP": 0.9,
            "repetitionPenalty": 1.1,
        }).encode("utf-8")
        url = f"{self.base_url}/v3/chat-completions/{self.model}"

        for attempt in range(self.max_retries + 1):
            self._wait_turn()
            request = urllib.request.Request(url, data=body, method="POST", headers={
                "Authorization": f"Bearer {self.api_key}",
                "X-NCP-CLOVASTUDIO-REQUEST-ID": uuid.uuid4().hex,
                "Content-Type": "application/json",
            })
            try:
                with urllib.request.urlopen(request, timeout=self.timeout) as response:
                    payload = json.loads(response.read().decode("utf-8"))
            except urllib.error.HTTPError as e:
                if e.code in RETRYABLE_STATUS and attempt < self.max_retries:
                    self.sleep(_retry_delay(e.headers.get("Retry-After"), attempt))
                    continue
                raise ClovaError(f"HTTP {e.code}: {e.read().decode('utf-8', 'replace')[:300]}") from e
            except (urllib.error.URLError, TimeoutError) as e:
                if attempt < self.max_retries:
                    self.sleep(_retry_delay(None, attempt))
                    continue
                raise ClovaError(f"연결 실패: {e}") from e

            status = payload.get("status", {})
            if str(status.get("code")) != "20000":
                raise ClovaError(f"응답 오류 {status.get('code')}: {status.get('message')}")
            result = payload["result"]
            self.usage.add(result.get("usage", {}))
            return result["message"]["content"]
        raise ClovaError("재시도 횟수를 넘었다")

    def _wait_turn(self) -> None:
        wait = self._last_call + self.min_interval - time.monotonic()
        if wait > 0:
            self.sleep(wait)
        self._last_call = time.monotonic()


def _retry_delay(retry_after: str | None, attempt: int) -> float:
    if retry_after:
        try:
            return float(retry_after)
        except ValueError:
            pass
    return min(60.0, 2.0 * 2 ** attempt)


_FENCE = re.compile(r"^```(?:json)?\s*|\s*```$")


def parse_json_lines(content: str) -> list[dict]:
    """모델 출력에서 JSON 객체만 골라낸다. 번호, 코드 블록, 배열 형태도 받아들이고 깨진 줄은 버린다."""
    content = _FENCE.sub("", content.strip())
    if content.startswith("["):
        try:
            data = json.loads(content)
            return [d for d in data if isinstance(d, dict)]
        except json.JSONDecodeError:
            pass
    items = []
    for line in content.splitlines():
        line = line.strip().rstrip(",")
        start = line.find("{")
        if start < 0:
            continue
        try:
            obj = json.loads(line[start:])
        except json.JSONDecodeError:
            continue
        if isinstance(obj, dict):
            items.append(obj)
    return items


def valid_series(item: dict) -> bool:
    title = str(item.get("title", "")).strip()
    synopsis = str(item.get("synopsis", "")).strip()
    return 2 <= len(title) <= 40 and 40 <= len(synopsis) <= 500


def valid_comment(item: dict) -> bool:
    return 2 <= len(str(item.get("text", "")).strip()) <= 200


# ---------------------------------------------------------------- 생성 계획과 실행

@dataclass
class Plan:
    kind: str
    to_make: dict[str, int]  # 장르 또는 라벨별로 더 만들 개수
    calls: int
    estimated_tokens: int


def series_plan(count: int, path: Path = texts.SERIES_TEXTS_FILE) -> Plan:
    have: dict[str, int] = {}
    for row in texts.read_jsonl(path):
        have[row["genre"]] = have.get(row["genre"], 0) + 1
    per_genre = -(-count // len(texts.GENRES))
    to_make = {g: max(0, per_genre - have.get(g, 0)) for g in texts.GENRES}
    calls = sum(-(-n // SERIES_BATCH) for n in to_make.values())
    tokens = calls * PROMPT_TOKENS_PER_CALL + sum(to_make.values()) * SERIES_TOKENS_PER_ITEM
    return Plan("series", to_make, calls, tokens)


def comment_plan(counts: dict[str, int], path: Path = texts.COMMENT_SEEDS_FILE) -> Plan:
    have: dict[str, int] = {}
    for row in texts.read_jsonl(path):
        have[row["label"]] = have.get(row["label"], 0) + 1
    to_make = {label: max(0, n - have.get(label, 0)) for label, n in counts.items()}
    calls = sum(-(-n // COMMENT_BATCH) for n in to_make.values())
    tokens = calls * PROMPT_TOKENS_PER_CALL + sum(to_make.values()) * COMMENT_TOKENS_PER_ITEM
    return Plan("comments", to_make, calls, tokens)


def make_series(client: ClovaClient, plan: Plan, path: Path = texts.SERIES_TEXTS_FILE,
                max_calls: int | None = None, log: Callable[[str], None] = print) -> int:
    seen = {row["title"] for row in texts.read_jsonl(path)}
    made = 0
    budget = max_calls if max_calls is not None else plan.calls * 2  # 중복과 형식 오류로 버리는 만큼 여유를 둔다
    for genre, remaining in plan.to_make.items():
        while remaining > 0 and client.usage.calls < budget:
            n = min(SERIES_BATCH, remaining)
            prompt = (
                f"장르가 '{genre}'인 가상의 웹 연재 작품 {n}개를 만들어라.\n"
                '각 줄에 {"title": "작품 제목", "synopsis": "작품 소개"} 형식의 JSON 객체 하나를 쓴다.\n'
                "제목은 20자 이내로 쓴다. 소개는 2~3문장으로 쓰고, 배경과 주인공과 갈등, 그리고 작품의 분위기"
                "(잔잔한, 긴장감 있는, 유쾌한, 아련한 같은 느낌)가 드러나게 쓴다. 작품마다 분위기를 다르게 한다."
            )
            rows = []
            for item in parse_json_lines(client.chat(prompt, max_tokens=n * SERIES_TOKENS_PER_ITEM + 200)):
                title = texts.clean(str(item.get("title", "")))
                if valid_series(item) and title not in seen:
                    seen.add(title)
                    rows.append({"genre": genre, "title": title, "synopsis": texts.clean(str(item["synopsis"])),
                                 "source": client.model})
            rows = rows[:remaining]
            texts.append_jsonl(path, rows)
            remaining -= len(rows)
            made += len(rows)
            log(f"[series] {genre}: +{len(rows)} (남은 {remaining}, 호출 {client.usage.calls})")
    return made


def make_comments(client: ClovaClient, plan: Plan, path: Path = texts.COMMENT_SEEDS_FILE,
                  max_calls: int | None = None, log: Callable[[str], None] = print) -> int:
    seen = {row["text"] for row in texts.read_jsonl(path)}
    made = 0
    budget = max_calls if max_calls is not None else plan.calls * 2
    for label, remaining in plan.to_make.items():
        while remaining > 0 and client.usage.calls < budget:
            n = min(COMMENT_BATCH, remaining)
            prompt = (
                f"웹 연재 회차에 달린 댓글 {n}개를 만들어라. 종류: {COMMENT_LABEL_GUIDE[label]}.\n"
                '각 줄에 {"text": "댓글 내용"} 형식의 JSON 객체 하나를 쓴다. 댓글은 한두 문장, 80자 이내로 쓰고 '
                "말투와 길이를 다양하게 한다."
            )
            rows = []
            for item in parse_json_lines(client.chat(prompt, max_tokens=n * COMMENT_TOKENS_PER_ITEM + 200)):
                text = texts.clean(str(item.get("text", "")))
                if valid_comment(item) and text not in seen:
                    seen.add(text)
                    rows.append({"label": label, "text": text, "source": client.model})
            rows = rows[:remaining]
            texts.append_jsonl(path, rows)
            remaining -= len(rows)
            made += len(rows)
            log(f"[comments] {label}: +{len(rows)} (남은 {remaining}, 호출 {client.usage.calls})")
    return made
