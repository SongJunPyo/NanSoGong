'use client';

import { goodsAttrs, optionAttrs } from '@/lib/facts';
import { useHydrated } from '@/lib/useHydrated';

// 상품 상세에서 실행기(#462)가 읽는 값 (#516). 화면에는 보이지 않는다.
// 상품 화면은 빌드 때 만들어 두므로, 도착 예정일은 브라우저에서 화면이 뜬 뒤 지금 시각으로 채운다 (그 전에는 속성이 없다).
export default function GoodsFacts({ product }) {
  const hydrated = useHydrated();
  return (
    <div hidden data-goods {...goodsAttrs(product, hydrated ? Date.now() : undefined)}>
      {product.dealProducts.map((d) => <span key={d.no} data-option {...optionAttrs(d)} />)}
    </div>
  );
}
