'use client';

import { useEffect, useState } from 'react';

// 오늘 자정까지 남은 시간 (타임딜)
function left() {
  const now = new Date();
  const end = new Date(now);
  end.setHours(24, 0, 0, 0);
  const s = Math.max(0, Math.floor((end - now) / 1000));
  const p = (v) => String(v).padStart(2, '0');
  return `${p(Math.floor(s / 3600))}:${p(Math.floor((s % 3600) / 60))}:${p(s % 60)}`;
}

export default function Countdown() {
  const [text, setText] = useState(null);
  useEffect(() => {
    setText(left());
    const t = setInterval(() => setText(left()), 1000);
    return () => clearInterval(t);
  }, []);
  return (
    <span className="num text-[34px] font-extrabold tracking-tight text-brand" aria-label="타임딜 남은 시간">
      {text ?? '--:--:--'}
    </span>
  );
}
