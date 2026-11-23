"""작품 소개와 댓글 문장.

CLOVA Studio로 만든 문장이 data/ 아래 JSONL 파일에 있으면 그것을 쓰고, 모자라는 만큼은
여기의 템플릿으로 채운다. 템플릿 문장은 API 키 없이 개발하고 테스트하기 위한 대체물이다.
"""
from __future__ import annotations

import json
import random
from pathlib import Path

DATA_DIR = Path(__file__).resolve().parent.parent / "data"
SERIES_TEXTS_FILE = DATA_DIR / "series_texts.jsonl"
COMMENT_SEEDS_FILE = DATA_DIR / "comment_seeds.jsonl"

GENRES = ["로맨스", "판타지", "액션", "일상", "스릴러", "드라마", "개그", "무협", "스포츠", "SF"]
COMMENT_LABELS = ["normal", "criticism", "spoiler", "ad", "abuse"]

# 스키마 길이 제한 (V1__init_schema.sql)
MAX_TITLE = 100
MAX_AUTHOR = 50
MAX_SYNOPSIS = 2000
MAX_COMMENT = 500
MAX_NICKNAME = 40


def clean(text: str) -> str:
    """TSV 한 칸에 들어가도록 탭과 줄바꿈을 공백으로 바꾼다."""
    return " ".join(text.replace("\t", " ").replace("\r", " ").replace("\n", " ").split())


def has_batchim(word: str) -> bool:
    last = word[-1]
    code = ord(last) - 0xAC00
    return 0 <= code <= 11171 and code % 28 != 0


def josa(word: str, with_batchim: str, without_batchim: str) -> str:
    return word + (with_batchim if has_batchim(word) else without_batchim)


# ---------------------------------------------------------------- 작품

_TITLE_ADJ = ["달빛", "푸른", "마지막", "비밀의", "잊혀진", "검은", "낡은", "작은", "붉은", "고요한", "환상의",
              "멈춘", "두 번째", "여름의", "겨울의", "새벽의", "황금빛", "부서진", "투명한", "거꾸로 가는",
              "열두 시의", "하얀", "은빛", "느린", "끝나지 않는"]
_TITLE_NOUN = ["정원", "도서관", "기사", "마녀", "편의점", "탐정", "약속", "계절", "궤도", "검", "왕관", "골목",
               "우체국", "등대", "학교", "카페", "던전", "성", "기차", "옥상", "식당", "궁전", "섬", "연구소",
               "체육관", "서점", "항구", "시계탑", "고양이", "용"]
_TITLE_PATTERNS = ["{adj} {noun}", "{noun}의 {noun2}", "{adj} {noun}의 {noun2}", "{noun} {num}번지",
                   "{noun}에서 만나요", "{adj} {noun} 일지", "어느 날 {noun}", "{noun} 사용 설명서",
                   "{noun2}을 지키는 {noun}", "{num}번째 {noun}"]

_AUTHOR_SURNAME = ["한", "윤", "서", "강", "도", "류", "문", "백", "송", "진", "하", "채", "남", "길", "모"]
_AUTHOR_NAME = ["새벽", "하람", "도윤", "서린", "이안", "다온", "시우", "온유", "로아", "해솔", "지오",
                "루다", "가람", "별", "봄", "누리"]
_AUTHOR_SUFFIX = ["", "", "", " 작가", "작", "공방", "스튜디오"]

_SETTING = {
    "로맨스": ["바닷가 작은 마을", "대형 출판사", "오래된 꽃집 골목", "대학 캠퍼스", "재벌가의 저택"],
    "판타지": ["마법이 사라져 가는 왕국", "용이 잠든 산맥", "차원의 틈이 열린 도시", "엘프와 인간이 공존하는 숲"],
    "액션": ["범죄 조직이 장악한 항구 도시", "지하 격투장", "폐허가 된 수도", "용병들이 모이는 국경"],
    "일상": ["동네 빨래방", "작은 자취방", "주말 농장", "골목 끝 분식집", "낡은 아파트 단지"],
    "스릴러": ["안개가 자주 끼는 섬", "폐쇄된 정신병원", "연쇄 실종이 이어지는 신도시", "외딴 산장"],
    "드라마": ["문을 닫기 직전의 동네 병원", "삼 대가 함께 사는 집", "지방 소도시의 방송국", "재개발 예정 시장"],
    "개그": ["사고만 치는 동아리방", "엉망진창 회사 탕비실", "평범하지 않은 하숙집", "이상한 편의점"],
    "무협": ["정파와 사파가 대립하는 강호", "몰락한 문파의 산채", "황궁 깊은 곳", "객잔이 늘어선 관도"],
    "스포츠": ["해체 위기의 고교 야구부", "만년 꼴찌 배구팀", "동네 복싱 체육관", "프로 리그 2부 팀"],
    "SF": ["궤도를 도는 거주 정거장", "인공지능이 행정을 맡은 도시", "테라포밍 중인 화성 기지", "시간 여행 관리국"],
}
_PROTAGONIST = {
    "로맨스": ["무뚝뚝한 편집자", "계약 결혼을 제안받은 디자이너", "첫사랑을 다시 만난 수의사", "비밀을 숨긴 바리스타"],
    "판타지": ["마력을 잃은 견습 마법사", "몰락한 귀족의 막내", "기억을 잃은 성기사", "용의 언어를 듣는 소녀"],
    "액션": ["은퇴한 경호원", "복수를 꿈꾸는 전직 형사", "이름 없는 용병", "조직을 배신한 운전사"],
    "일상": ["사회 초년생", "은퇴한 수학 교사", "밤에만 일하는 제빵사", "고양이 세 마리와 사는 대학원생"],
    "스릴러": ["사건 기록을 정리하는 신입 기자", "불면증에 시달리는 법의관", "실종된 동생을 찾는 언니", "말을 잃은 목격자"],
    "드라마": ["빚을 떠안은 장남", "꿈을 접은 전직 배우", "늦깎이 신입 간호사", "고향으로 돌아온 요리사"],
    "개그": ["운만 좋은 신입 사원", "허세 가득한 동아리 회장", "말이 많은 경비원", "모든 걸 진지하게 받아들이는 고양이"],
    "무협": ["단전이 막힌 문파의 후계자", "복수를 맹세한 떠돌이 검객", "의술을 숨긴 객잔 주인", "황실의 숨겨진 호위"],
    "스포츠": ["부상에서 돌아온 투수", "키가 작은 센터", "뒤늦게 운동을 시작한 직장인", "감독이 된 전직 스타"],
    "SF": ["정비 담당 안드로이드", "지구를 본 적 없는 청소년", "기억을 판매하는 중개인", "규칙을 어긴 시간 관리관"],
}
_EVENT = {
    "로맨스": ["뜻밖의 동거를 시작하게 된다", "오래전 약속의 의미를 다시 묻는다", "서로의 거짓말을 알게 된다"],
    "판타지": ["금지된 서고의 문을 연다", "왕위 계승 다툼에 휘말린다", "사라진 마법의 근원을 찾아 떠난다"],
    "액션": ["마지막 의뢰를 받는다", "도시 전체를 상대로 싸우게 된다", "빼앗긴 것을 되찾으려 한다"],
    "일상": ["작은 가게를 물려받는다", "매일 같은 시간에 같은 사람을 만난다", "이웃들의 사소한 고민을 듣게 된다"],
    "스릴러": ["같은 날짜가 적힌 편지를 계속 받는다", "모두가 거짓말을 하는 마을에 들어간다", "자신이 용의자라는 사실을 안다"],
    "드라마": ["흩어진 가족을 다시 모으려 한다", "문 닫을 위기의 일터를 지키려 한다", "십 년 만에 진실을 마주한다"],
    "개그": ["매일 황당한 사건에 휘말린다", "잘못 보낸 메시지 하나로 소동을 일으킨다", "엉뚱한 오해로 영웅이 된다"],
    "무협": ["전설의 비급을 손에 넣는다", "강호의 맹약을 깨뜨린 배후를 쫓는다", "사라진 스승의 행방을 찾는다"],
    "스포츠": ["전국 대회 출전을 목표로 삼는다", "라이벌과 같은 팀이 된다", "마지막 시즌에 모든 것을 건다"],
    "SF": ["정거장의 숨겨진 구역을 발견한다", "인공지능의 오류를 혼자 알아챈다", "과거의 자신에게서 메시지를 받는다"],
}
_TWIST = ["하지만 모든 일에는 숨겨진 이유가 있었다.", "그 선택이 모두의 운명을 바꾸기 시작한다.",
          "예상하지 못한 동료들이 하나둘 곁에 모인다.", "진실에 가까워질수록 지켜야 할 것도 늘어난다.",
          "그리고 아무도 몰랐던 과거가 조금씩 드러난다."]
_MOOD = ["잔잔하고 따뜻한 분위기의 이야기.", "숨 막히는 긴장감이 이어지는 이야기.", "유쾌하고 가벼운 이야기.",
         "쓸쓸하고 아련한 여운이 남는 이야기.", "웃다가 울게 되는 이야기.", "어둡고 묵직한 이야기.",
         "설레는 장면이 가득한 이야기.", "통쾌한 반전이 이어지는 이야기."]
_GIVEN_NAMES = ["하윤", "지호", "서진", "도하", "연우", "은재", "태오", "나린", "유건", "세아", "준", "다인"]


def offline_series_texts(rng: random.Random, count: int, used_titles: set[str] | None = None) -> list[dict]:
    used = set(used_titles or ())
    result = []
    while len(result) < count:
        genre = GENRES[len(result) % len(GENRES)]
        title = _unique_title(rng, used)
        name = rng.choice(_GIVEN_NAMES)
        synopsis = " ".join([
            f"{rng.choice(_SETTING[genre])}, {rng.choice(_PROTAGONIST[genre])} {josa(name, '은', '는')}"
            f" {rng.choice(_EVENT[genre])}.",
            rng.choice(_TWIST),
            rng.choice(_MOOD),
        ])
        result.append({"genre": genre, "title": title, "synopsis": synopsis, "source": "template"})
    return result


def _unique_title(rng: random.Random, used: set[str]) -> str:
    for _ in range(50):
        noun, noun2 = rng.sample(_TITLE_NOUN, 2)
        title = rng.choice(_TITLE_PATTERNS).format(adj=rng.choice(_TITLE_ADJ), noun=noun, noun2=noun2,
                                                  num=rng.randint(2, 99))
        if title not in used:
            used.add(title)
            return title
    n = 2
    while f"{title} {n}" in used:
        n += 1
    used.add(f"{title} {n}")
    return f"{title} {n}"


def author_name(rng: random.Random) -> str:
    return rng.choice(_AUTHOR_SURNAME) + rng.choice(_AUTHOR_NAME) + rng.choice(_AUTHOR_SUFFIX)


# ---------------------------------------------------------------- 회원, 회차 부제

_NICK_A = ["졸린", "배고픈", "용감한", "수줍은", "느긋한", "부지런한", "엉뚱한", "다정한", "시원한", "반짝이는",
           "조용한", "명랑한", "심심한", "새벽의", "주말의"]
_NICK_B = ["고양이", "판다", "독자", "여우", "토끼", "펭귄", "다람쥐", "곰", "부엉이", "수달", "햄스터", "고래"]

_SUBTITLE = ["시작", "첫 만남", "비밀", "약속", "오해", "그날 밤", "반격", "선택", "귀환", "진실", "이별",
             "재회", "폭풍 전야", "작은 균열", "숨겨진 방", "마지막 기회", "새로운 동료", "어긋난 계획"]


def nickname(rng: random.Random) -> str:
    return f"{rng.choice(_NICK_A)}{rng.choice(_NICK_B)}{rng.randint(1, 9999)}"


def episode_title(rng: random.Random, episode_no: int) -> str:
    if rng.random() < 0.6:
        return f"{episode_no}화. {rng.choice(_SUBTITLE)}"
    return f"{episode_no}화"


# ---------------------------------------------------------------- 댓글

_COMMENT_TEMPLATES = {
    "normal": ["이번 화 진짜 재밌어요", "다음 주까지 어떻게 기다리죠", "작화 점점 좋아지네요", "주인공 표정 연기 최고",
               "오늘도 잘 보고 갑니다", "마지막 장면 소름 돋았어요", "작가님 건강 챙기세요", "이 장면 몇 번이나 다시 봤어요",
               "브금 깔고 보니까 더 좋네요", "벌써 끝났다고요?", "조연들 서사도 좋아요", "대사 하나하나가 좋다",
               "정주행 세 번째입니다", "이번 화는 좀 쉬어 가는 느낌", "드디어 만났다", "웃다가 울었어요"],
    "criticism": ["이번 화는 전개가 좀 늘어지네요", "작화가 예전보다 아쉬워요", "주인공 행동이 이해가 잘 안 돼요",
                  "요즘 분량이 너무 짧은 것 같아요", "개연성이 조금 부족하게 느껴졌어요", "초반이 더 재밌었던 것 같아요"],
    "spoiler": ["다음 화에 {name} 결국 죽어요", "{subj} 사실 흑막이었음 원작에 나옴", "결말에서 둘이 헤어짐 미리 알고 보세요",
                "이거 {name} 배신하는 거 복선임 다음 화에 바로 나와요", "원작 보면 {name} 기억 되찾고 돌아감",
                "곧 {subj} 왕이 되는데 그 전에 한 명 죽음"],
    "ad": ["하루 30분 부업으로 월 300 example.com/job", "무료 코인 지급 이벤트 링크 클릭 example.net",
           "단톡방에서 리딩 받고 수익 인증 example.org/vip", "웹툰 무료로 보는 사이트 있음 example.com/free",
           "선착순 100명 상품권 지급 example.net/event", "투자 문의는 프로필 링크로 example.org"],
    "abuse": ["작가 수준 진짜 바닥이네", "이딴 걸 돈 받고 파냐", "댓글 쓰는 사람들 수준 알 만하다", "그림 실력 퇴화했냐",
              "이걸 재밌다고 하는 사람들 이해가 안 됨", "작가 그냥 접어라", "스토리 산으로 가는 거 언제 고침",
              "보는 내가 다 창피하다"],
}
_COMMENT_SUFFIX = ["", "", "", " ㅋㅋ", " ㅠㅠ", "!!", "...", " 진짜로", " ㄹㅇ"]


def offline_comment_seeds(rng: random.Random, counts: dict[str, int]) -> list[dict]:
    result = []
    for label in COMMENT_LABELS:
        for _ in range(counts.get(label, 0)):
            name = rng.choice(_GIVEN_NAMES)
            text = rng.choice(_COMMENT_TEMPLATES[label]).format(name=name, subj=josa(name, "이", "가"))
            result.append({"label": label, "text": text, "source": "template"})
    return result


def vary_comment(rng: random.Random, text: str) -> str:
    return clean(text + rng.choice(_COMMENT_SUFFIX))[:MAX_COMMENT]


# ---------------------------------------------------------------- JSONL 파일

def read_jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    rows = []
    with path.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


def append_jsonl(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8") as f:
        for row in rows:
            f.write(json.dumps(row, ensure_ascii=False) + "\n")


def load_series_texts(rng: random.Random, count: int, path: Path = SERIES_TEXTS_FILE) -> tuple[list[dict], dict]:
    stored = _round_robin_by_genre([r for r in read_jsonl(path) if r.get("genre") in GENRES])[:count]
    filled = offline_series_texts(rng, count - len(stored), {r["title"] for r in stored})
    return stored + filled, {"stored": len(stored), "template": len(filled)}


def _round_robin_by_genre(rows: list[dict]) -> list[dict]:
    """파일은 장르별로 이어서 쌓이므로, 앞에서부터 자르면 작은 규모에서 한 장르만 남는다. 장르를 번갈아 꺼낸다."""
    queues = {g: [r for r in rows if r["genre"] == g] for g in GENRES}
    result = []
    for i in range(max((len(q) for q in queues.values()), default=0)):
        result.extend(q[i] for q in queues.values() if i < len(q))
    return result


def load_comment_seeds(rng: random.Random, path: Path = COMMENT_SEEDS_FILE) -> tuple[list[dict], dict]:
    stored = [r for r in read_jsonl(path) if r.get("label") in COMMENT_LABELS]
    if stored:
        return stored, {"stored": len(stored), "template": 0}
    seeds = offline_comment_seeds(rng, {"normal": 400, "criticism": 30, "spoiler": 40, "ad": 30, "abuse": 30})
    return seeds, {"stored": 0, "template": len(seeds)}
