'use client';

import { goodsAttrs, optionAttrs } from '@/lib/facts';
import { useHydrated } from '@/lib/useHydrated';

// 상품 상세에서 실행기(#462)가 읽는 값 (#516). 화면에는 보이지 않는다.
// 상품 화면은 빌드 때 만들어 두므로, 도착 예정일은 브라우저에서 화면이 뜬 뒤 지금 시각으로 계산한다.
// 재고 여부와 도착 예정일이 따로 나타나지 않게, 블록 전체를 화면이 뜬 뒤 한 번에 그린다 (실행기는 [data-goods] 가 생길 때까지 기다린다).
export default function GoodsFacts({ product }) {
  const hydrated = useHydrated();
  if (!hydrated) return null;
  return (
    <div hidden data-goods {...goodsAttrs(product, Date.now())}>
      {product.dealProducts.map((d) => <span key={d.no} data-option {...optionAttrs(d)} />)}
    </div>
  );
}
