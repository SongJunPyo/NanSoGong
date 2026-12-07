'use client';

import { IconMinus, IconPlus } from './Icons';

export default function QuantityStepper({ value, onChange, min = 1, max = 40, size = 'md', label = '수량' }) {
  const h = size === 'sm' ? 'h-[30px]' : 'h-[32px]';
  return (
    <div className={`inline-flex ${h} w-[88px] items-center justify-between rounded-[3px] border border-[#dddfe1] bg-white`} role="group" aria-label={label}>
      <button
        type="button"
        aria-label="수량내리기"
        disabled={value <= min}
        onClick={() => onChange(Math.max(min, value - 1))}
        className="flex h-full w-[28px] items-center justify-center text-ink disabled:text-[#dddddd]"
      >
        <IconMinus />
      </button>
      <span className="text-[14px] font-medium tabular-nums" aria-live="polite">{value}</span>
      <button
        type="button"
        aria-label="수량올리기"
        disabled={value >= max}
        onClick={() => onChange(Math.min(max, value + 1))}
        className="flex h-full w-[28px] items-center justify-center text-ink disabled:text-[#dddddd]"
      >
        <IconPlus />
      </button>
    </div>
  );
}
