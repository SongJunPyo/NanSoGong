'use client';

import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useEffect, useState } from 'react';
import Logo from '@/components/Logo';
import { fetchOrder, useMall, useMallReady } from '@/lib/store';
import { paymentByPath } from '@/lib/payment';
import { num } from '@/lib/format';

// 결제사 화면 흉내. 실제 결제 연동은 없다. 승인 = 결제 완료, 취소 = 주문서로 돌아감.
export default function ProcessView({ method }) {
  const hydrated = useMallReady();
  const router = useRouter();
  const params = useSearchParams();
  const orderNo = params.get('orderNo');
  const session = useMall((s) => s.session);
  const completePayment = useMall((s) => s.completePayment);
  const cancelPayment = useMall((s) => s.cancelPayment);
  const [order, setOrder] = useState(undefined);   // undefined 읽는 중 · null 없음
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState('');
  const pm = paymentByPath(method);

  useEffect(() => {
    if (!hydrated) return undefined;
    if (!session || !orderNo) {
      setOrder(null);
      return undefined;
    }
    let alive = true;
    fetchOrder(orderNo).then((r) => alive && setOrder(r.ok ? r.data.order : null));
    return () => {
      alive = false;
    };
  }, [hydrated, session, orderNo]);

  if (!hydrated || order === undefined) return null;

  if (!order || !pm || order.memberId !== session || order.paymentStatus !== 'PENDING') {
    return (
      <div className="wrap py-28 text-center">
        <h1 className="text-[22px] font-semibold">결제를 진행할 수 없어요</h1>
        <p className="mt-3 text-[15px] text-ink-2">이미 결제했거나 취소한 주문일 수 있어요. 주문 내역에서 확인해주세요.</p>
        <Link href="/mypage/order" className="btn btn-primary mt-8 h-12 px-8 text-[15px]">주문 내역 보기</Link>
      </div>
    );
  }

  return (
    <div className="wrap py-14">
      <div className="mx-auto w-full max-w-[420px] overflow-hidden rounded-2xl border border-line bg-white shadow-[0_12px_40px_rgba(0,0,0,.08)]">
        <div className="flex items-center justify-between bg-wash px-6 py-4">
          <span className="text-[15px] font-semibold">{pm.label}</span>
          <span className="rounded-full bg-white px-2.5 py-1 text-[11px] font-medium text-ink-2">시연용 결제 화면</span>
        </div>
        <div className="px-6 pb-6 pt-8">
          <Logo size="sm" />
          <p className="mt-6 text-[14px] text-ink-2">결제할 금액</p>
          <p className="mt-1 text-[34px] font-bold tracking-tight">{num(order.amounts.total)}원</p>
          <dl className="mt-6 space-y-2 border-t border-line-soft pt-5 text-[14px]">
            <div className="flex justify-between"><dt className="text-ink-2">주문번호</dt><dd className="tabular-nums">{order.orderNo}</dd></div>
            <div className="flex justify-between"><dt className="text-ink-2">상품</dt><dd className="max-w-[220px] truncate">{order.items[0].name}{order.items.length > 1 ? ` 외 ${order.items.length - 1}개` : ''}</dd></div>
            <div className="flex justify-between"><dt className="text-ink-2">결제수단</dt><dd>{pm.label}</dd></div>
          </dl>
          <p className="mt-6 rounded-[6px] bg-brand-tint px-4 py-3 text-[13px] leading-relaxed text-brand-deep">
            실제 돈은 빠져나가지 않아요. 승인을 누르면 주문이 결제 완료로 바뀌어요.
          </p>
          {failed && <p role="alert" className="mt-4 text-[13px] text-sale">{failed}</p>}
          <div className="mt-6 grid grid-cols-[1fr_2fr] gap-2">
            <button
              type="button"
              disabled={busy}
              className="btn btn-line h-[52px] text-[15px]"
              onClick={async () => {
                setBusy(true);
                const res = await cancelPayment(order.orderNo);
                router.replace(res.ok ? `/order/checkout/${res.checkoutId}` : '/cart');
              }}
            >
              결제 취소
            </button>
            <button
              type="button"
              disabled={busy}
              className="btn btn-primary h-[52px] text-[15px]"
              onClick={async () => {
                setBusy(true);
                const res = await completePayment(order.orderNo);
                if (res.ok) {
                  router.replace(`/order/checkout/success?orderNo=${order.orderNo}`);
                  return;
                }
                setBusy(false);
                setFailed(res.code === 'EXPIRED'
                  ? '주문서 유효 시간(30분)이 지나 결제할 수 없어요. 난소공에서 주문서를 다시 만들어주세요.'
                  : '결제를 진행할 수 없어요. 주문 내역에서 상태를 확인해주세요.');
              }}
            >
              {busy ? '결제 중…' : `${num(order.amounts.total)}원 결제 승인`}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
