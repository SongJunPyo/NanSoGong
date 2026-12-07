"""LangSmith 에 올라간 추적에 개인정보 · 비밀값이 남았는지 점검한다 (#475).

    cd ai
    python -m scripts.check_traces                                  # .env 의 LANGSMITH_PROJECT, 최근 8일
    python -m scripts.check_traces --project nansogong-dev --days 14

- LangSmith 에서 읽기만 한다 (모델을 부르지 않는다). 키는 환경변수 또는 저장소 .env 의 LANGSMITH_API_KEY
- 걸린 것은 실행 ID · 칸 위치 · 검사 종류만 출력한다. 값은 출력하지 않고 (칸 이름이 전화번호 같은 모양이면 그것도 가린다),
  내려받은 기록을 파일로 남기지 않는다
- 종료 코드: 0 = 걸린 것 없음, 1 = 걸린 것 있음, 2 = 검사하지 못함 (실행 0개 · 키 없음 · LangSmith 거절. 통과가 아니다)
- 검사 세 가지
  ① 글 모양: app/tracing.py 가 지우는 모양(전화번호 · 사업자번호 · 이메일 · API 키)이 글에 남아 있다
  ② 민감 칸: app/tracing.py 의 민감 키인데 값이 [REDACTED] 가 아니다
  ③ 의심 칸: 이름의 단어가 SUSPECT_WORDS 로 시작하거나 끝나는데 마스킹 목록에도 ALLOWED_KEYS 에도 없다 (새로 생긴 칸).
     걸리면 그 칸을 마스킹 목록(app/tracing.py)과 ALLOWED_KEYS 중 어디에 넣을지 정한다
- 못 잡는 것: 글 속에 섞인 사람 이름 · 주소 (정해진 모양이 없다), `name` 칸에 든 사람 이름 (메뉴 · 품목 이름과 같은 칸 이름)
- pytest 는 tests/test_check_traces.py 가 가짜 기록으로 검사 함수만 확인한다. 실제 LangSmith 는 부르지 않는다
"""

import argparse
import re
import sys
from collections.abc import Iterable, Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

from langsmith import Client
from langsmith.utils import LangSmithError

from app.config import Settings
from app.tracing import REDACTED, _SENSITIVE_PATTERNS, _is_sensitive_key, mask

# 실행 기록에서 훑는 칸. 마스킹이 걸리지 않는 칸(name · tags · events · extra 중 metadata 밖)과 #563 이전 기록까지 보려고 모두 훑는다
SCANNED_FIELDS = ("name", "tags", "inputs", "outputs", "error", "events", "extra")
# 칸 이름의 단어가 이것으로 시작하거나 끝나면 사람 정보일 수 있다고 본다 (names · username · birthday · telephone)
SUSPECT_WORDS = frozenset({"name", "phone", "tel", "mobile", "email", "address", "addr", "birth", "account", "card"})
# 위 단어가 있어도 사람 정보가 아닌 칸. app/tracing.py 처럼 '_' · '-' 를 빼고 소문자로 비교한다
ALLOWED_KEYS = frozenset({
    "name", "menuname", "menunames", "basemenuname", "suggestedname", "rejectedname",    # 메뉴 · 품목 · 실행 이름
    "itemname", "productname", "optionname",
    "suppliername",                             # 거래처 상호
    "accountref",                               # 쇼핑몰 계정 참조값 (계정 정보가 아니다)
    "modelname", "lsmodelname", "runname",      # LangChain 이 붙이는 모델 · 실행 이름
    "lsexamplename",                            # LangSmith 평가가 붙이는 데이터셋 예시 이름 (evals/)
})

_WORD = re.compile(r"[A-Z]+(?![a-z])|[A-Z]?[a-z]+")    # phoneNumber · phone_number · PHONE → 단어로 나눈다


def _is_suspect_key(key: object) -> bool:
    if not isinstance(key, str) or key.lower().replace("_", "").replace("-", "") in ALLOWED_KEYS:
        return False
    words = [word.lower() for word in _WORD.findall(key)]
    return any(word.startswith(suspect) or word.endswith(suspect) for word in words for suspect in SUSPECT_WORDS)


def _is_left(value: Any) -> bool:
    """지워지지 않은 값이 들어 있는가. 숫자 · 빈 값 · 이미 지운 글은 아니다."""
    if isinstance(value, str):
        return bool(value) and not value.startswith("[REDACTED")
    return isinstance(value, (list, dict)) and bool(value)


def find_leaks(value: Any, path: str = "") -> Iterator[tuple[str, str]]:
    """값 안에서 걸린 곳마다 (칸 위치, 검사 종류)를 낸다. 값 자체는 내지 않는다."""
    if isinstance(value, dict):
        for key, child in value.items():
            shown = mask(str(key))                  # 칸 이름이 전화번호 · 이메일이면 위치에도 가려서 찍는다
            child_path = f"{path}.{shown}" if path else shown
            if shown != str(key):
                yield child_path, "칸 이름에 지워야 할 글 모양"
            if _is_sensitive_key(key):
                if child != REDACTED:
                    yield child_path, "민감 칸이 지워지지 않음"
                continue
            if _is_suspect_key(key) and _is_left(child):
                yield child_path, "의심 칸 (마스킹 목록 · 허용 목록에 없음)"
            yield from find_leaks(child, child_path)
    elif isinstance(value, (list, tuple)):
        for index, child in enumerate(value):
            yield from find_leaks(child, f"{path}[{index}]")
    elif isinstance(value, str):
        for pattern, replacement in _SENSITIVE_PATTERNS:
            if pattern.search(value):
                yield path, f"글 모양 {replacement}"


def check_runs(runs: Iterable[dict]) -> tuple[int, list[tuple[str, str, str]]]:
    """(검사한 실행 수, 걸린 것 목록). 걸린 것 하나는 (실행 ID, 칸 위치, 검사 종류)."""
    count, found = 0, []
    for run in runs:
        count += 1
        scanned = {name: run.get(name) for name in SCANNED_FIELDS}
        found += [(str(run["id"]), path, kind) for path, kind in find_leaks(scanned)]
    return count, found


def report(count: int, found: list[tuple[str, str, str]]) -> int:
    """결과를 출력하고 종료 코드를 돌려준다."""
    if count == 0:
        print("검사한 실행이 없습니다. 통과가 아닙니다 (프로젝트 이름 · 기간 · 키 권한을 확인하세요)")
        return 2
    for run_id, path, kind in found:
        print(f"{run_id}  {path}  {kind}")
    print(f"실행 {count}개 검사, {len(found)}건")
    return 1 if found else 0


def main() -> int:
    parser = argparse.ArgumentParser(description="LangSmith 추적 개인정보 점검")
    parser.add_argument("--project", help="기본: LANGSMITH_PROJECT")
    parser.add_argument("--days", type=int, default=8, help="최근 며칠 치를 볼지 (기본 8: 주 1회 점검에 빈 구간이 없게)")
    args = parser.parse_args()
    settings = Settings(_env_file=Path(__file__).resolve().parents[2] / ".env")
    project = args.project or settings.langsmith_project

    api_key = settings.langsmith_api_key.get_secret_value()
    if not api_key:
        print("LANGSMITH_API_KEY 가 없습니다 (환경변수 또는 저장소 .env)")
        return 2
    since = datetime.now(UTC) - timedelta(days=args.days)
    runs = Client(api_key=api_key).list_runs(project_name=project, start_time=since)
    print(f"프로젝트 {project}, 최근 {args.days}일")
    try:
        return report(*check_runs(run.model_dump() for run in runs))
    except LangSmithError as exc:               # 403 = 읽기 권한이 없는 키 (조직 단위 서비스 키 등, ai/README.md 환경변수 표)
        print(f"LangSmith 에서 읽지 못했습니다. 통과가 아닙니다: {exc}")
        return 2


if __name__ == "__main__":
    sys.exit(main())
