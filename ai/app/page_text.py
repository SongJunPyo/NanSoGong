"""브라우저 화면 글(접근성 트리)을 모델에 보내기 전에 개인정보를 가린다 (#461).

contracts/browser-tools/README.md "가리기": 실행기가 먼저 가리고, AI 워커가 모델에 보내기 직전에 한 번 더 가린다.
이 파일은 AI 워커 쪽 한 겹이다. 실행기가 놓친 것을 막는 것이 목적이라 실행기 규칙을 믿지 않고 따로 본다.

- 값 하나(따옴표 안 글, 또는 "역할: 글" 꼴의 글)를 단위로 본다. 누를 요소 표시([ref=e12])는 건드리지 않는다
- 전화번호가 든 값은 통째로 [전화번호], 주소로 보이는 값은 통째로 [주소]. 이름 · 상세 주소가 같은 값에 붙어 나오기 때문이다
- 이름은 "○○님" 꼴만 알아본다 (머리말 계정 이름). 이름이 라벨과 따로 나오는 화면(주문서 · 마이페이지)은
  글을 아예 보내지 않는 것으로 막는다 (is_private_page)
"""

import re
from urllib.parse import urlsplit

NAME_TAG = "[이름]"
PHONE_TAG = "[전화번호]"
ADDRESS_TAG = "[주소]"

# 모델에 글을 보내지 않는 화면. 주문서는 주문자 · 받는 분 · 배송지가 모두 보이고, 나머지는 일에 필요 없는 개인 화면이다
PRIVATE_PATHS = ("/order/checkout", "/mypage", "/member")

# 휴대폰 · 지역번호 전화 (010-0000-1234, 01000001234, 02-123-4567, 031.123.4567)
_PHONE = re.compile(r"(?<!\d)0\d{1,2}[-.\s]?\d{3,4}[-.\s]?\d{4}(?!\d)")
_REGION = (
    r"(?:서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|충청북도|충청남도|전북|전남|전라북도|전라남도"
    r"|경북|경남|경상북도|경상남도|제주)\S*"
)
# 도로명 (서울특별시 성동구 가상로 12) · 지번 (서울특별시 강남구 역삼동 123-45). 시 · 도 다음에 시 · 군 · 구가 없어도 된다 (세종)
_ADDRESS = re.compile(
    rf"(?<!\S){_REGION}\s+(?:\S+[시군구]\s+)*\S+(?:로|길)\s*\d+"
    rf"|(?<!\S){_REGION}\s+(?:\S+[시군구]\s+)+\S+[동읍면리가]\s+\d+(?:-\d+)?"
)
_HONORIFIC = re.compile(r"\S+님(?![\w])")
_QUOTED = re.compile(r'"((?:[^"\\]|\\.)*)"')
_UNQUOTED_VALUE = re.compile(r"^(\s*-\s*[^:\"]+?:\s+)(.+)$")   # - text: 서울특별시 … (따옴표 없는 글)
# - searchbox "검색어를 입력해주세요": 입력한 글 [ref=e2] (입력칸 값은 이름 뒤 콜론 다음에 따옴표 없이 온다)
_FIELD_VALUE = re.compile(r'^(.*"(?:\s*\[[^\]]*\])*:\s+)(.+?)((?:\s*\[[^\]]*\])*)$')


def mask_value(value: str) -> str:
    """값 하나를 가린다: 주소면 [주소], 전화번호가 들었으면 [전화번호], "○○님" 은 [이름]님. 루프 기록의 입력 글에도 쓴다."""
    if _ADDRESS.search(value):
        return ADDRESS_TAG
    if _PHONE.search(value):
        return PHONE_TAG
    return _HONORIFIC.sub(f"{NAME_TAG}님", value)


def mask_page_text(text: str) -> str:
    """화면 글의 값마다 전화번호 · 주소 · "○○님" 을 가린다. 줄 구조와 [ref=…] 는 그대로 둔다. 두 번 가려도 같다."""
    lines = []
    for line in text.splitlines():
        if '"' in line:
            line = _QUOTED.sub(lambda m: f'"{mask_value(m.group(1))}"', line)
            m = _FIELD_VALUE.match(line)
            if m:
                line = m.group(1) + mask_value(m.group(2)) + m.group(3)
        else:
            m = _UNQUOTED_VALUE.match(line)
            if m:
                line = m.group(1) + mask_value(m.group(2))
        lines.append(line)
    return "\n".join(lines)


def is_private_page(url: str) -> bool:
    """주문서 · 결제 · 마이페이지 · 로그인 · 회원가입 화면인가 (모델에 글을 보내지 않는다)."""
    path = urlsplit(url).path.rstrip("/") or "/"
    return any(path == prefix or path.startswith(prefix + "/") for prefix in PRIVATE_PATHS)


def text_for_model(url: str, text: str) -> str | None:
    """모델에 보낼 화면 글. 보내면 안 되는 화면이면 None."""
    if is_private_page(url):
        return None
    return mask_page_text(text)
