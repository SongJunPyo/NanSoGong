'use client';

import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useState } from 'react';
import HanLogo from './HanLogo';
import { useMall } from '@/lib/store';

function safeInternal(url) {
  return url && url.startsWith('/') && !url.startsWith('//') ? url : '/main';
}

export default function HanLoginForm() {
  const router = useRouter();
  const params = useSearchParams();
  const login = useMall((s) => s.login);
  const [error, setError] = useState('');
  const [show, setShow] = useState(false);
  const next = safeInternal(params.get('internalUrl'));

  const submit = async (e) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget);
    const id = String(f.get('id') ?? '').trim();
    const pw = String(f.get('password') ?? '');
    if (!id) return setError('아이디를 입력해주세요');
    if (!pw) return setError('비밀번호를 입력해주세요');
    const res = await login(id, pw);
    if (!res.ok) return setError(res.message);
    router.replace(next);
    return undefined;
  };

  return (
    <div className="mx-auto w-full max-w-[400px] py-12">
      <form onSubmit={submit} noValidate className="rounded-[14px] bg-white px-8 pb-8 pt-10 shadow-[0_2px_10px_-2px_rgba(0,0,0,.06),0_0_1px_rgba(0,0,0,.28)]">
        <h1 className="flex justify-center"><HanLogo /><span className="sr-only">로그인</span></h1>
        <div className="mt-8 overflow-hidden rounded-[8px] border border-line focus-within:border-ink-3">
          <label htmlFor="hb-id" className="sr-only">아이디</label>
          <input id="hb-id" name="id" autoComplete="username" placeholder="아이디 입력" className="h-[50px] w-full border-b border-line px-4 text-[15px] outline-none placeholder:text-[#a5a5a5]" />
          <div className="relative">
            <label htmlFor="hb-pw" className="sr-only">비밀번호</label>
            <input
              id="hb-pw"
              name="password"
              type={show ? 'text' : 'password'}
              autoComplete="current-password"
              placeholder="비밀번호 입력"
              className="h-[50px] w-full px-4 pr-12 text-[15px] outline-none placeholder:text-[#a5a5a5]"
            />
            <button
              type="button"
              aria-label={show ? '비밀번호 숨기기' : '비밀번호 보기'}
              aria-pressed={show}
              onClick={() => setShow((v) => !v)}
              className="absolute right-3 top-1/2 -translate-y-1/2 p-1 text-ink-3 hover:text-ink"
            >
              <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true">
                <path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z" />
                <circle cx="12" cy="12" r="3" />
                {!show && <path d="M4 20L20 4" strokeLinecap="round" />}
              </svg>
            </button>
          </div>
        </div>
        {error && <p role="alert" className="mt-3 text-[13px] text-sale">{error}</p>}
        <button type="submit" className="btn btn-primary mt-4 h-[52px] w-full">로그인</button>
        <label className="mt-4 flex items-center gap-2 text-[13px] text-ink-2">
          <input type="checkbox" className="h-4 w-4" defaultChecked /> 로그인 상태 유지
        </label>
      </form>
      <p className="mt-5 flex justify-center gap-4 text-[13px] text-ink-2">
        <Link href={`/member/signup?internalUrl=${encodeURIComponent(next)}`} className="font-semibold text-ink">회원가입</Link>
        <span aria-hidden="true" className="text-line">|</span>
        <span>시연 계정 <b className="num font-semibold text-ink">cafe01</b> / <b className="num font-semibold text-ink">demo1234</b></span>
      </p>
    </div>
  );
}
