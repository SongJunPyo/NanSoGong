"""브라우저 화면 글 가리기 (#461). 실행기 · 모델 없이 글만 본다."""

import json
from pathlib import Path

import pytest

from app.page_text import ADDRESS_TAG, NAME_TAG, PHONE_TAG, is_private_page, mask_page_text, text_for_model

CONTRACT = Path(__file__).resolve().parents[2] / "contracts" / "browser-tools"
CART = "https://saebyeok-mall.example.com/cart"


# ---------- 가리는 것 ----------


def test_header_account_name_is_masked_and_ref_kept():
    text = '  - navigation "내 메뉴":\n    - link "한빛카페님" [ref=e4]'

    assert mask_page_text(text) == f'  - navigation "내 메뉴":\n    - link "{NAME_TAG}님" [ref=e4]'


@pytest.mark.parametrize("phone", ["010-0000-1234", "01000001234", "010 0000 1234", "02-123-4567", "031-123-4567", "031.123.4567"])
def test_value_with_phone_number_is_masked_whole(phone):
    # 이름과 전화번호가 한 값에 붙어 나오므로 값을 통째로 가린다 (데모 쇼핑몰 배송지: "한빛카페, 010-0000-1234")
    assert mask_page_text(f'- text "한빛카페, {phone}"') == f'- text "{PHONE_TAG}"'


@pytest.mark.parametrize(
    "address",
    [
        "서울특별시 성동구 가상로 12 1층 한빛카페",     # 데모 쇼핑몰 시연 계정 배송지
        "경기도 성남시 분당구 판교역로 235",
        "세종특별자치시 한누리대로 2130",               # 시 · 군 · 구가 없는 도로명
        "서울특별시 강남구 역삼동 123-45",              # 지번
        "부산 해운대구 해운대해변로 264",
    ],
)
def test_value_with_address_is_masked_whole(address):
    assert mask_page_text(f'- text "{address}"') == f'- text "{ADDRESS_TAG}"'


def test_unquoted_value_is_masked_too():
    # 접근성 트리는 글을 따옴표 없이 "역할: 글" 로 줄 수도 있다
    text = "  - paragraph: 서울특별시 성동구 가상로 12 1층 한빛카페\n  - paragraph: 한빛카페, 010-0000-1234"

    assert mask_page_text(text) == f"  - paragraph: {ADDRESS_TAG}\n  - paragraph: {PHONE_TAG}"


@pytest.mark.parametrize(
    "typed, masked",
    [
        ("한빛카페 010-0000-1234", PHONE_TAG),
        ("서울특별시 성동구 가상로 12", ADDRESS_TAG),
        ("한빛카페님", f"{NAME_TAG}님"),
    ],
)
def test_typed_field_value_after_colon_is_masked(typed, masked):
    # 입력칸 값은 접근성 이름 뒤 콜론 다음에 따옴표 없이 온다
    text = f'  - searchbox "검색어를 입력해주세요": {typed} [ref=e2]'

    assert mask_page_text(text) == f'  - searchbox "검색어를 입력해주세요": {masked} [ref=e2]'


def test_typed_search_keyword_and_group_headers_are_kept():
    text = '  - searchbox "검색어를 입력해주세요": 원두 1kg [ref=e2]\n  - region "상온 상품":\n  - navigation "내 메뉴":'

    assert mask_page_text(text) == text


# ---------- 가리지 않는 것 ----------


@pytest.mark.parametrize(
    "value",
    [
        "25,000원",
        "50,000원 주문하기",
        "5100201",                       # 상품 번호
        "2026-12-05 도착 예정",
        "하우스 블렌드 원두 (1kg X 2개)",
        "서울우유 1L",                   # 지역 이름으로 시작하는 상품명
        "제주 감귤 주스 1L X 12개",
        "강원 평창 목장 우유 900ml",
        "배송지 변경",
        "수량올리기",
    ],
)
def test_shop_values_are_not_masked(value):
    text = f'- text "{value}" [ref=e9]'

    assert mask_page_text(text) == text


def test_contract_example_is_already_masked_and_stays_the_same():
    page = json.loads((CONTRACT / "response.page.json").read_text(encoding="utf-8"))["page"]

    assert mask_page_text(page["text"]) == page["text"]
    assert mask_page_text(mask_page_text(page["text"])) == page["text"]       # 두 번 가려도 같다


def test_whole_cart_page_keeps_structure():
    raw = (
        '- banner:\n'
        '  - navigation "내 메뉴":\n'
        '    - link "한빛카페님" [ref=e4]\n'
        '- main:\n'
        '  - heading "배송지" [level=3]\n'
        '  - text "서울특별시 성동구 가상로 12 1층 한빛카페"\n'
        '  - button "50,000원 주문하기" [ref=e40]'
    )

    masked = mask_page_text(raw)

    assert masked.splitlines()[2] == f'    - link "{NAME_TAG}님" [ref=e4]'
    assert masked.splitlines()[5] == f'  - text "{ADDRESS_TAG}"'
    assert masked.splitlines()[6] == '  - button "50,000원 주문하기" [ref=e40]'
    assert "한빛카페" not in masked and "가상로" not in masked


# ---------- 보내지 않는 화면 ----------


@pytest.mark.parametrize(
    "path",
    [
        "/order/checkout/CK-8F21",
        "/order/checkout/process/toss?orderNo=1",
        "/order/checkout/success?orderNo=1",
        "/mypage/address",
        "/mypage",
        "/member/login?internalUrl=/cart",
    ],
)
def test_private_pages_are_not_sent_to_the_model(path):
    url = f"https://saebyeok-mall.example.com{path}"

    assert is_private_page(url)
    assert text_for_model(url, '- text "한빛카페, 010-0000-1234"') is None


@pytest.mark.parametrize("path", ["/main", "/search?sword=원두", "/goods/5100201", "/cart", "/membership-event", "/order"])
def test_shop_pages_are_sent_masked(path):
    url = f"https://saebyeok-mall.example.com{path}"

    assert not is_private_page(url)
    assert text_for_model(url, '- link "한빛카페님" [ref=e4]') == f'- link "{NAME_TAG}님" [ref=e4]'
