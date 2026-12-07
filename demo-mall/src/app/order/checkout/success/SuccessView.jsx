'use client';

import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useEffect, useState } from 'react';
import { IconCheck } from '@/components/Icons';
import { fetchOrder, useMall, useMallReady } from '@/lib/store';
import { num } from '@/lib/format';

export default function SuccessView() {
  const hydrated = useMallReady();
  const orderNo = useSearchParams().get('orderNo');
  const session = useMall((s) => s.session);
  // 서버가 준 주문 · 돌아갈 주소. 돌아갈 주소는 서버가 연결 때 등록한 주소와 맞는지 확인한 뒤 ?checkoutId= 를 붙여 준다 (#482)
  const [loaded, setLoaded] = useState(undefined);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    if (!hydrated) return undefined;
    if (!session || !orderNo) {
      setLoaded(null);
      return undefined;
    }
    let alive = true;
    fetchOrder(orderNo).then((r) => alive && setLoaded(r.ok ? r.data : null));
    return () => {
      alive = false;
    };
  }, [hydrated, session, orderNo]);

  if (!hydrated || loaded === undefined) return null;
  const order = loaded?.order;
  const returnUrl = loaded?.returnUrl ?? null;
  if (!order || order.paymentStatus !== 'PAID') {
    return (
      <div className="wrap py-28 text-center">
        <h1 className="text-[22px] font-semibold">완료된 주문을 찾을 수 없어요</h1>
        <Link href="/mypage/order" className="btn btn-primary mt-8 h-12 px-8 text-[15px]">주문 내역 보기</Link>
      </div>
    );
  }

  return (
    <div className="wrap">
      <div className="mx-auto max-w-[520px] py-20 text-center">
        <span className="mx-auto flex h-16 w-16 items-center justify-center rounded-full bg-brand text-white">
          <IconCheck width="32" height="32" />
        </span>
        <h1 className="mt-6 text-[26px] font-semibold tracking-[-0.03em]">주문을 완료했어요.</h1>
        <p className="mt-2 text-[15px] text-ink-2">{loaded.memberName}님의 주문이 정상적으로 완료되었습니다.</p>

        <dl className="mt-10 rounded-[6px] border border-line-soft text-left text-[15px]">
          <div className="flex items-center justify-between border-b border-line-soft px-6 py-4">
            <dt className="text-ink-2">주문번호</dt>
            <dd className="flex items-center gap-2">
              <span className="font-medium tabular-nums" data-order-no>{order.orderNo}</span>
              <button
                type="button"
                className="rounded-[3px] border border-line px-2 py-0.5 text-[12px] text-ink-2 hover:border-ink"
                onClick={async () => {
                  try {
                    await navigator.clipboard.writeText(order.orderNo);
                    setCopied(true);
                  } catch {
                    setCopied(false);
                  }
                }}
              >
                복사
              </button>
            </dd>
          </div>
          <div className="flex justify-between px-6 py-4">
            <dt className="text-ink-2">최종 결제금액</dt>
            <dd className="font-bold">{num(order.amounts.total)}원</dd>
          </div>
        </dl>
        <p role="status" className="mt-2 h-5 text-[13px] text-brand">{copied ? '주문번호가 복사되었어요.' : ''}</p>

        <div className="mt-6 grid grid-cols-2 gap-2">
          <Link href="/mypage/order" className="btn btn-line h-[52px] text-[15px]">주문 상세보기</Link>
          {returnUrl ? (
            <a href={returnUrl} className="btn btn-primary h-[52px] text-[15px]">난소공으로 돌아가기</a>
          ) : (
            <Link href="/main" className="btn btn-primary h-[52px] text-[15px]">쇼핑 계속하기</Link>
          )}
        </div>
        <p className="mt-8 text-[12px] leading-relaxed text-ink-3">[주문완료] 상태일 경우에만 주문 취소가 가능해요. 시연용 주문이라 실제로 배송되지 않아요.</p>
      </div>
    </div>
  );
}
