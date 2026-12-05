'use client';

import Link from 'next/link';
import { useEffect, useState } from 'react';
import PackShot from './PackShot';
import { IconChevron } from './Icons';
import { getProduct } from '@/data/products';

const SLIDES = [
  {
    bg: '#E4EEE8',
    ink: '#16392F',
    title: '카페 사장님의\n새벽 장보기',
    body: '밤 11시 전에 주문하면 내일 아침 7시 전에 매장 앞에 놓여 있어요.',
    href: '/search?sword=%EC%9A%B0%EC%9C%A0&page=1',
    cta: '우유 보러 가기',
    products: ['5100103', '5100201', '5100402'],
  },
  {
    bg: '#F1E9DB',
    ink: '#4A3320',
    title: '4만 원부터\n배송비 0원',
    body: '시럽 · 콜드브루 · 아이스티처럼 무거운 재료도 한 번에 담아 보세요.',
    href: '/search?sword=%EC%BD%9C%EB%93%9C%EB%B8%8C%EB%A3%A8&page=1',
    cta: '콜드브루 보러 가기',
    products: ['5100501', '5100901', '5101001'],
  },
  {
    bg: '#F6E3E3',
    ink: '#5A1F27',
    title: '딸기라떼\n준비할 시간',
    body: '논산 설향 딸기부터 수제 딸기청, 냉동 딸기까지 모았어요.',
    href: '/search?sword=%EB%94%B8%EA%B8%B0&page=1',
    cta: '딸기 보러 가기',
    products: ['5100301', '5100305', '5100302'],
  },
];

export default function HeroBanner() {
  const [index, setIndex] = useState(0);
  const [paused, setPaused] = useState(false);

  useEffect(() => {
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (paused || reduce) return undefined;
    const t = setInterval(() => setIndex((i) => (i + 1) % SLIDES.length), 6000);
    return () => clearInterval(t);
  }, [paused]);

  const go = (d) => setIndex((i) => (i + d + SLIDES.length) % SLIDES.length);

  return (
    <section
      aria-roledescription="carousel"
      aria-label="기획전"
      className="relative overflow-hidden"
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)}
      onBlur={() => setPaused(false)}
    >
      <div className="relative h-[420px] sm:h-[370px]">
        {SLIDES.map((s, i) => (
          <div
            key={s.title}
            role="group"
            aria-roledescription="slide"
            aria-label={`${i + 1} / ${SLIDES.length}`}
            aria-hidden={i !== index}
            inert={i !== index}
            className={`absolute inset-0 transition-opacity duration-700 ${i === index ? 'opacity-100' : 'opacity-0'}`}
            style={{ background: s.bg }}
          >
            <div className="wrap flex h-full flex-col justify-center gap-6 sm:flex-row sm:items-center sm:justify-between">
              <div style={{ color: s.ink }} className="pt-6 sm:pt-0">
                <h2 className="whitespace-pre-line font-display text-[34px] leading-[1.22] tracking-[-0.03em] sm:text-[46px]">{s.title}</h2>
                <p className="mt-4 max-w-[340px] text-[15px] leading-relaxed opacity-80">{s.body}</p>
                <Link
                  href={s.href}
                  className="mt-6 inline-flex h-11 items-center rounded-full px-6 text-[14px] font-semibold text-white"
                  style={{ background: s.ink }}
                >
                  {s.cta}
                </Link>
              </div>
              <div className="flex items-end justify-center gap-2 sm:gap-0 sm:pr-6" aria-hidden="true">
                {s.products.map((no, k) => {
                  const p = getProduct(no);
                  return (
                    <div key={no} className={`w-[96px] sm:w-[170px] ${k === 1 ? 'sm:-mx-6 sm:mb-6 sm:w-[200px]' : ''}`}>
                      {p && <PackShot product={p} bare />}
                    </div>
                  );
                })}
              </div>
            </div>
          </div>
        ))}
      </div>
      <div className="wrap pointer-events-none absolute inset-x-0 bottom-5 flex justify-end">
        <div className="pointer-events-auto flex items-center gap-1 rounded-full bg-black/25 px-2 py-1 text-[12px] text-white">
          <button type="button" onClick={() => go(-1)} aria-label="이전 배너" className="p-0.5"><IconChevron dir="left" width="16" height="16" /></button>
          <span className="tabular-nums" aria-live="polite">{index + 1} / {SLIDES.length}</span>
          <button type="button" onClick={() => go(1)} aria-label="다음 배너" className="p-0.5"><IconChevron dir="right" width="16" height="16" /></button>
        </div>
      </div>
    </section>
  );
}
