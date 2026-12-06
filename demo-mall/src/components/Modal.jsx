'use client';

import { useEffect, useRef } from 'react';

// 기본 dialog 요소로 만든 창. Esc · 바깥 클릭으로 닫힌다.
export default function Modal({ open, onClose, labelledBy, children, width = 'w-[400px]' }) {
  const ref = useRef(null);

  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    if (open && !el.open) el.showModal();
    if (!open && el.open) el.close();
  }, [open]);

  return (
    <dialog
      ref={ref}
      aria-labelledby={labelledBy}
      onClose={onClose}
      onClick={(e) => {
        if (e.target === ref.current) onClose();
      }}
      className={`m-auto max-w-[calc(100vw-32px)] ${width} rounded-xl bg-white p-0 text-ink backdrop:bg-black/40`}
    >
      {open && children}
    </dialog>
  );
}
