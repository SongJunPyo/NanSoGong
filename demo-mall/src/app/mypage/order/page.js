'use client';

import Link from 'next/link';
import { useEffect, useState } from 'react';
import PackShot from '@/components/PackShot';
import { getProduct } from '@/data/products';
import { fetchOrders, useMall } from '@/lib/store';
import { paymentLabel } from '@/lib/payment';
import { formatDateTime, num } from '@/lib/format';
import { isReadableOrder, orderAttrs, orderLineAttrs } from '@/lib/facts';

const STATUS = {
  PENDING: { label: '결제 대기', cls: 'bg-[#FFF4E5] text-[#B26A00]' },
  PAID: { label: '결제 완료', cls: 'bg-brand-tint text-brand' },
  CANCELED: { label: '결제 취소', cls: 'bg-wash text-ink-3' },
};

function OrderCard({ order }) {
  const [open, setOpen] = useState(false);
  const first = order.items[0];
  const p = getProduct(first.productNo);
  const st = STATUS[order.paymentStatus];
  return (
    // 실행기가 주문 내역에서 주문서 번호 · 결제 상태로 결제를 확인한다 (#457 결정 1 · 10). 읽는 값은 lib/facts.js (#516)
    // 결제 취소한 주문은 data-order 를 붙이지 않는다 (계약에 없는 상태)
    <li className="rounded-[6px] border border-line-soft" {...orderAttrs(order)}>
      {/* 품목은 상세를 접어 두어도 읽을 수 있게 따로 둔다 */}
      {isReadableOrder(order) && (
        <div hidden>
          {order.items.map((it) => <span key={it.dealNo} data-order-line {...orderLineAttrs(it)} />)}
        </div>
      )}
      <div className="flex items-center justify-between border-b border-line-soft px-5 py-3.5">
        <span className="text-[15px] font-medium">{formatDateTime(order.orderedAt)}</span>
        <button type="button" aria-expanded={open} onClick={() => setOpen((v) => !v)} className="text-[13px] text-ink-2 hover:text-ink">
          {open ? '접기' : '주문내역 상세보기'}
        </button>
      </div>
      <div className="flex gap-4 px-5 py-4">
        <div className="w-[60px] shrink-0 overflow-hidden rounded-[3px]">{p && <PackShot product={p} />}</div>
        <dl className="grid flex-1 grid-cols-[72px_1fr] gap-y-1 text-[13px]">
          <dt className="text-ink-3">상품명</dt>
          <dd className="font-medium">{first.name}{order.items.length > 1 ? ` 외 ${order.items.length - 1}건` : ''}</dd>
          <dt className="text-ink-3">주문번호</dt>
          <dd className="tabular-nums">{order.orderNo}</dd>
          <dt className="text-ink-3">주문서</dt>
          <dd className="tabular-nums">{order.checkoutId}</dd>
          <dt className="text-ink-3">결제방법</dt>
          <dd>{paymentLabel(order.paymentMethod)}</dd>
          <dt className="text-ink-3">결제금액</dt>
          <dd>{num(order.amounts.total)}원</dd>
        </dl>
        <span className={`h-fit shrink-0 rounded-full px-3 py-1 text-[12px] font-semibold ${st.cls}`}>{st.label}</span>
      </div>
      {open && (
        <div className="border-t border-line-soft bg-wash/60 px-5 py-4">
          <ul className="space-y-2 text-[13px]">
            {order.items.map((it) => (
              <li key={it.dealNo} className="flex justify-between gap-3">
                <span className="min-w-0 truncate">{it.name}{it.optionName ? ` · ${it.optionName}` : ''}</span>
                <span className="shrink-0 text-ink-2">{it.quantity}개 · {num(it.salesPrice * it.quantity)}원</span>
              </li>
            ))}
          </ul>
          <p className="mt-3 border-t border-line-soft pt-3 text-[13px] text-ink-2">
            배송지: {order.address ? `${order.address.address1} ${order.address.address2}` : '-'}
          </p>
        </div>
      )}
    </li>
  );
}

export default function OrderListPage() {
  const session = useMall((s) => s.session);
  const [loaded, setLoaded] = useState(null);   // { session, status, orders }

  useEffect(() => {
    if (!session) return undefined;
    let alive = true;
    fetchOrders().then((r) => alive && setLoaded({ session, status: r.status, orders: r.ok ? r.data.orders : [] }));
    return () => {
      alive = false;
    };
  }, [session]);

  // 실행기(LIST_ORDERS)는 제목 "주문 내역"이 보이면 바로 카드를 읽는다. 목록을 받기 전에는 제목을 그리지 않는다
  if (!loaded || loaded.session !== session) return <div className="min-h-[40vh]" />;
  if (loaded.status !== 200) {
    return (
      <div className="py-24 text-center">
        <p className="text-[15px] text-ink-2">주문 내역을 불러오지 못했어요. 잠시 후 다시 시도해주세요.</p>
      </div>
    );
  }
  const { orders } = loaded;

  return (
    <>
      <div className="flex items-end justify-between border-b border-ink/80 pb-4">
        <h1 className="text-[22px] font-semibold">주문 내역</h1>
        <span className="text-[13px] text-ink-3">최근 주문부터 보여드려요</span>
      </div>
      {orders.length === 0 ? (
        <div className="py-24 text-center">
          <p className="text-[15px] text-ink-2">아직 주문한 상품이 없어요</p>
          <Link href="/main" className="btn btn-outline mt-6 h-11 px-8 text-[14px]">쇼핑하러 가기</Link>
        </div>
      ) : (
        <ul className="mt-5 space-y-4">{orders.map((o) => <OrderCard key={o.orderNo} order={o} />)}</ul>
      )}
    </>
  );
}
