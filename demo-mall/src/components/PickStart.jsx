'use client';

import { useEffect } from 'react';
import { PICK_LIMIT, savePick } from '@/lib/pick';

// 난소공 "쇼핑몰에서 찾아보기"로 열린 검색 화면의 안내. 돌아갈 주소(서버가 확인한 값)를 이 브라우저에 기억한다
export default function PickStart({ returnUrl }) {
  useEffect(() => savePick(returnUrl), [returnUrl]);
  return (
    <div role="status" className="mb-5 flex flex-wrap items-center justify-between gap-2 rounded-[8px] bg-brand-tint px-4 py-3 text-[14px]">
      <p>
        <b className="font-semibold text-brand">난소공</b>에서 주로 살 상품을 찾고 있어요. 상품을 눌러 고른 뒤 <b className="font-semibold">공유</b>를 눌러 주세요.
        <span className="ml-1 text-ink-3">(상위 {PICK_LIMIT}개)</span>
      </p>
      <a href={returnUrl} className="text-[13px] text-ink-3 underline">취소하고 돌아가기</a>
    </div>
  );
}
