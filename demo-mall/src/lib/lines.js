// 장바구니 · 주문서 줄과 금액 계산. 화면과 서버(src/server)가 같이 쓴다 (store.js 에서 옮김, #482).
import { getDeal, getSeller, shippingFee } from '@/data/products';

// 배송비는 판매자별로 계산해서 더한다 (새벽곳간은 판매자가 하나뿐이라 기존 규칙과 같다)
export function sellerSubtotals(lines) {
  const by = {};
  lines.forEach((l) => {
    by[l.sellerId] = (by[l.sellerId] ?? 0) + l.salesPrice * l.quantity;
  });
  return by;
}

export function calcAmounts(lines) {
  const productTotal = lines.reduce((s, l) => s + l.basePrice * l.quantity, 0);
  const salesTotal = lines.reduce((s, l) => s + l.salesPrice * l.quantity, 0);
  const discount = productTotal - salesTotal;
  const subs = sellerSubtotals(lines);
  const deliveryFee = Object.entries(subs).reduce((s, [id, sub]) => s + shippingFee(getSeller(id), sub), 0);
  return { productTotal, discount, deliveryFee, total: salesTotal + deliveryFee, salesTotal, sellerCount: Object.keys(subs).length };
}

export function cartLines(items) {
  return items
    .map((it) => {
      const found = getDeal(it.dealNo);
      if (!found) return null;
      const { product, deal } = found;
      return {
        ...it,
        product,
        deal,
        sellerId: product.seller.id,
        basePrice: deal.basePrice,
        salesPrice: deal.salesPrice,
        unavailable: deal.isSoldOut,
      };
    })
    .filter(Boolean);
}
