// 상품 검색 (GET /shop/v1/products?keyword=). 난소공 Spring 이 발주 제안 때 대안 상품을 찾는다 (SHOP_BASE_URL).
// 로그인 없이 공개한다 (화면 검색과 같은 정보). 응답 모양은 src/lib/shopApi.js
import { searchProducts } from '@/data/products';
import { keywordOf, searchView } from '@/lib/shopApi';
import { json } from '@/server/http';

export const dynamic = 'force-dynamic';

export function GET(request) {
  const keyword = keywordOf(new URL(request.url).searchParams.get('keyword'));
  if (!keyword) return json(400, { code: 'INVALID_REQUEST' });
  return json(200, searchView(keyword, searchProducts({ keyword })));
}
