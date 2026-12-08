// 상품 하나 (GET /shop/v1/products/{productId}). 난소공 Spring 이 발주 제안 때 지정 상품을 확인한다 (SHOP_BASE_URL).
// 로그인 없이 공개한다 (상품 상세와 같은 정보). 도착 예정일은 요청 시각 기준. 응답 모양은 src/lib/shopApi.js
import { getProduct } from '@/data/products';
import { productView } from '@/lib/shopApi';
import { json } from '@/server/http';

export const dynamic = 'force-dynamic';

export async function GET(_request, { params }) {
  const { productId } = await params;
  const product = getProduct(productId);
  if (!product) return json(404, { code: 'PRODUCT_NOT_FOUND' });
  return json(200, productView(product, Date.now()));
}
