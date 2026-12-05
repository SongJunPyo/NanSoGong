'use client';

import { useMall } from '@/lib/store';
import { PAYMENT_METHODS } from '@/lib/payment';

export default function PaymentPage() {
  const current = useMall((s) => s.payments[s.session]);
  const setDefaultPayment = useMall((s) => s.setDefaultPayment);

  return (
    <>
      <div className="border-b border-ink/80 pb-4">
        <h1 className="text-[22px] font-semibold">결제수단</h1>
        <p className="mt-1 text-[13px] text-ink-3">여기서 고른 결제수단이 다음 주문서에 자동으로 선택돼요. 시연용이라 카드 · 계좌 정보는 받지 않아요.</p>
      </div>
      <fieldset className="mt-6">
        <legend className="sr-only">기본 결제수단</legend>
        <ul className="space-y-2">
          {PAYMENT_METHODS.map((m) => {
            const active = current === m.code;
            return (
              <li key={m.code}>
                <label className={`flex cursor-pointer items-center justify-between rounded-[6px] border px-5 py-4 ${active ? 'border-brand bg-brand-tint/60' : 'border-line hover:border-ink-3'}`}>
                  <span className="flex items-center gap-3 text-[15px]">
                    <input type="radio" name="default-payment" className="h-[18px] w-[18px] accent-[var(--color-brand)]" checked={active} onChange={() => setDefaultPayment(m.code)} />
                    {m.label}
                  </span>
                  {active && <span className="text-[12px] font-semibold text-brand">기본 결제수단</span>}
                </label>
              </li>
            );
          })}
        </ul>
      </fieldset>
    </>
  );
}
