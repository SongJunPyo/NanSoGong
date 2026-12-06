'use client';

// "난소공과 연결하기" 허락 화면 (#465, OAuth 흉내).
// 열리면 서버에 요청 값(client_id · redirect_uri · return_url)을 먼저 확인한다. 확인 안 된 redirect_uri 로는 취소도 보내지 않는다.
// 허락하면 code 를 받아 redirect_uri 로 돌려보낸다. 결제 후 돌아갈 주소(return_url)도 이 브라우저에 등록한다.

import { usePathname, useRouter, useSearchParams } from 'next/navigation';
import { useEffect, useState } from 'react';
import { MALL } from '@/mall/config';
import { useMall } from '@/lib/store';
import { useHydrated } from '@/lib/useHydrated';

function withParams(base, params) {
  const url = new URL(base);
  Object.entries(params).forEach(([k, v]) => url.searchParams.set(k, v));
  return url.toString();
}

async function post(body) {
  const res = await fetch('/api/connect/code', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  return res.ok ? res.json() : null;
}

export default function AuthorizeView() {
  const hydrated = useHydrated();
  const router = useRouter();
  const pathname = usePathname();
  const params = useSearchParams();
  const session = useMall((s) => s.session);
  const member = useMall((s) => (s.session ? s.members[s.session] : null));
  const rememberConnection = useMall((s) => s.rememberConnection);
  const [checked, setChecked] = useState(null); // null 확인 중 · true 통과 · false 실패
  const [busy, setBusy] = useState(false);

  const request = {
    clientId: params.get('client_id'),
    redirectUri: params.get('redirect_uri'),
    returnUrl: params.get('return_url'),
  };
  const state = params.get('state') ?? '';

  useEffect(() => {
    if (!hydrated) return;
    if (!session) {
      router.replace(`/member/login?internalUrl=${encodeURIComponent(`${pathname}?${params.toString()}`)}`);
      return;
    }
    let alive = true;
    post({ ...request, dryRun: true }).then((r) => alive && setChecked(Boolean(r?.ok)));
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [hydrated, session]);

  if (!hydrated || !session || checked === null) return null;

  if (!checked) {
    return (
      <div className="py-28 text-center">
        <h1 className="text-[22px] font-semibold">연결 요청을 확인할 수 없어요</h1>
        <p className="mt-3 text-[15px] text-ink-2">난소공 앱에서 다시 연결해 주세요.</p>
      </div>
    );
  }

  async function approve() {
    setBusy(true);
    const r = await post({ ...request, loginId: session });
    if (!r?.code) {
      setBusy(false);
      setChecked(false);
      return;
    }
    rememberConnection(session, request.returnUrl);
    window.location.assign(withParams(request.redirectUri, { code: r.code, state }));
  }

  function cancel() {
    window.location.assign(withParams(request.redirectUri, { error: 'access_denied', state }));
  }

  return (
    <div className="mx-auto w-full max-w-[420px] py-20">
      <h1 className="page-title !pb-6">난소공과 연결하기</h1>
      <div className="rounded-[6px] border border-line-soft px-6 py-5 text-[15px] leading-relaxed">
        <p>
          난소공이 <strong>{member?.name ?? session}</strong>님 계정으로 상품 조회 · 장바구니 · 주문서 만들기를 해요.
          결제는 하지 않아요.
        </p>
        <p className="mt-3 text-[13px] text-ink-2">
          비밀번호는 난소공에 전달되지 않아요. 연결은 난소공 앱의 연동 관리에서 언제든 끊을 수 있어요. ({MALL.name})
        </p>
      </div>
      <div className="mt-8 flex gap-3">
        <button type="button" className="btn btn-line h-[52px] flex-1 text-[15px]" onClick={cancel} disabled={busy}>
          취소
        </button>
        <button type="button" className="btn btn-primary h-[52px] flex-1 text-[15px]" onClick={approve} disabled={busy}>
          연결하기
        </button>
      </div>
    </div>
  );
}
