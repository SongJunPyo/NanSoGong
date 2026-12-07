// 난소공 "쇼핑몰에서 찾아보기" (품목의 주요 거래처 상품 고르기).
//   난소공 화면이 /search?sword=우유&pick=1&return_url=… 로 이 쇼핑몰을 연다.
//   검색 화면이 돌아갈 주소를 이 브라우저(sessionStorage)에 기억하고, 상품 상세의 [등록]이
//   고른 상품 정보를 붙여 그 주소로 돌려보낸다. 돌아갈 주소는 서버가 허용 목록(NANSOGONG_REDIRECT_URIS)과
//   출처가 같은지 먼저 확인한다 (connectToken.allowedReturnUrl).

export const PICK_LIMIT = 10; // 고르기 화면에 보여 줄 상품 수
const KEY = 'nansogong-pick';
const TTL_MS = 60 * 60 * 1000; // 1시간 지나면 고르기를 끝난 것으로 본다

/**
 * 돌아갈 주소 + 고른 상품 → 난소공으로 돌아갈 주소. 기존 쿼리는 두고 상품 칸만 덧붙인다.
 * 상품 칸: mallKey · productRef · optionId · productName · sellerName · packAmount(용량 숫자) · packUnit(g · mL · 개) · packKind(포장 모양) · price(판매가)
 */
export function pickShareHref(returnUrl, { mallKey, product, deal }) {
  const u = new URL(returnUrl);
  const params = {
    mallKey,
    productRef: product.no,
    optionId: deal?.no ?? '',
    productName: deal?.optionName ? `${product.name} · ${deal.optionName}` : product.name,
    sellerName: product.seller?.name ?? '',
    // 품목 화면이 포장 규격 · 구매 단가를 미리 채운다 (사장님이 고칠 수 있다)
    packAmount: product.unit?.amount ? String(product.unit.amount) : '',
    packUnit: product.unit?.label ?? '',
    packKind: product.kind ?? '',
    price: Number.isFinite(deal?.salesPrice ?? product.salesPrice) ? String(deal?.salesPrice ?? product.salesPrice) : '',
  };
  Object.entries(params).forEach(([k, v]) => (v ? u.searchParams.set(k, v) : u.searchParams.delete(k)));
  return u.toString();
}

/** 고르기 시작 (검색 화면). 저장소를 못 쓰면 조용히 넘어간다 — 그때는 [등록] 버튼이 보이지 않는다 */
export function savePick(returnUrl, now = Date.now()) {
  try {
    sessionStorage.setItem(KEY, JSON.stringify({ returnUrl, at: now }));
  } catch {
    // 저장소를 막은 브라우저
  }
}

/** 고르는 중이면 { returnUrl }, 아니면 null */
export function loadPick(now = Date.now()) {
  try {
    const value = JSON.parse(sessionStorage.getItem(KEY) ?? 'null');
    if (!value?.returnUrl || !(now - value.at < TTL_MS)) return null;
    return { returnUrl: value.returnUrl };
  } catch {
    return null;
  }
}

export function clearPick() {
  try {
    sessionStorage.removeItem(KEY);
  } catch {
    // 저장소를 막은 브라우저
  }
}
