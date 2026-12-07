'use client';

import { useState } from 'react';
import { IconMinus, IconPlus } from './Icons';
import { DEFAULT_MAX_EA } from '@/data/products';

// 수량 조절: +/- 버튼과 숫자 입력칸. 입력칸의 접근성 이름은 label 이다 (AI 실행기가 한 번에 수량을 넣는다, #516).
// 입력 중 빈 칸 · 최소보다 작은 값은 바로 반영하지 않고, 칸을 벗어나면 마지막으로 반영한 수량으로 돌린다.
// 최대보다 크면 최대로 줄여 칸에도 줄인 값을 보여 준다 (칸 · 금액 · 장바구니 수량이 같게).
export default function QuantityStepper({ value, onChange, min = 1, max = DEFAULT_MAX_EA, size = 'md', label = '수량' }) {
  const h = size === 'sm' ? 'h-[30px]' : 'h-[32px]';
  const [draft, setDraft] = useState(null);         // 입력 중인 글자 (null = 입력 중 아님)

  const type = (text) => {
    if (!/^\d*$/.test(text)) return;
    if (text === '') {
      setDraft(text);
      return;
    }
    const n = Math.min(max, Number(text));
    setDraft(Number(text) > max ? String(n) : text);
    if (n >= min && n !== value) onChange(n);
  };

  return (
    <div className={`inline-flex ${h} w-[104px] items-center justify-between rounded-[3px] border border-[#dddfe1] bg-white`} role="group" aria-label={label}>
      <button
        type="button"
        aria-label="수량내리기"
        disabled={value <= min}
        onClick={() => onChange(Math.max(min, value - 1))}
        className="flex h-full w-[28px] shrink-0 items-center justify-center text-ink disabled:text-[#dddddd]"
      >
        <IconMinus />
      </button>
      <input
        type="text"
        inputMode="numeric"
        aria-label={label}
        value={draft ?? String(value)}
        onChange={(e) => type(e.target.value)}
        onFocus={(e) => e.target.select()}
        onBlur={() => setDraft(null)}
        className="h-full w-0 min-w-0 flex-1 bg-transparent text-center text-[14px] font-medium tabular-nums outline-none"
      />
      <button
        type="button"
        aria-label="수량올리기"
        disabled={value >= max}
        onClick={() => onChange(Math.min(max, value + 1))}
        className="flex h-full w-[28px] shrink-0 items-center justify-center text-ink disabled:text-[#dddddd]"
      >
        <IconPlus />
      </button>
    </div>
  );
}
