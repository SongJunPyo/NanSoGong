'use client';

import { useSyncExternalStore } from 'react';

const subscribe = () => () => {};

// 서버 렌더 때는 false, 브라우저에서는 true. 저장소 값(로그인 · 장바구니)을 그리기 전에 쓴다.
export function useHydrated() {
  return useSyncExternalStore(subscribe, () => true, () => false);
}
