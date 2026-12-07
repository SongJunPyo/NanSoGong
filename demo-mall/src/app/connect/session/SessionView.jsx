'use client';

// 난소공 연결 토큰으로 로그인 (#465). 실행기(Playwright) 고정 코드가 /connect/session#token=… 으로 연다.
// 토큰을 주소 # 뒤에 둬서 서버 기록에 남지 않게 하고, 읽자마자 주소에서 지운다.
// 실패하면 제목 "연결이 만료됐어요" 를 보여 준다. 실행기는 이 제목으로 NEEDS_AUTH · SESSION_EXPIRED 를 판단한다.

import { useEffect, useRef, useState } from 'react';
import { useMall } from '@/lib/store';
import { useHydrated } from '@/lib/useHydrated';

export default function SessionView() {
  const hydrated = useHydrated();
  const loginAs = useMall((s) => s.loginAs);
  const rememberConnection = useMall((s) => s.rememberConnection);
  const [failed, setFailed] = useState(false);
  const started = useRef(false);

  useEffect(() => {
    if (!hydrated || started.current) return;
    started.current = true;
    const token = new URLSearchParams(window.location.hash.slice(1)).get('token');
    window.history.replaceState(null, '', window.location.pathname);
    if (!token) {
      setFailed(true);
      return;
    }
    fetch('/api/connect/session', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token }),
    })
      .then((res) => (res.ok ? res.json() : null))
      .then((r) => {
        if (!r || !loginAs(r.loginId).ok) {
          setFailed(true);
          return;
        }
        if (r.returnUrl) rememberConnection(r.loginId, r.returnUrl);
        window.location.replace('/main');
      })
      .catch(() => setFailed(true));
  }, [hydrated, loginAs, rememberConnection]);

  if (!failed) return null;
  return (
    <div className="py-28 text-center">
      <h1 className="text-[22px] font-semibold">연결이 만료됐어요</h1>
      <p className="mt-3 text-[15px] text-ink-2">난소공 앱의 연동 관리에서 다시 연결해 주세요.</p>
    </div>
  );
}
