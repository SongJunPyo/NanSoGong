'use client';

import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useState } from 'react';
import { useMall } from '@/lib/store';

// 같은 사이트 안의 경로로만 돌아간다 (외부 주소로 보내지 않기)
function safeInternal(url) {
  return url && url.startsWith('/') && !url.startsWith('//') ? url : '/main';
}

export default function LoginForm() {
  const router = useRouter();
  const params = useSearchParams();
  const login = useMall((s) => s.login);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const next = safeInternal(params.get('internalUrl'));

  const submit = async (e) => {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const id = String(form.get('id') ?? '').trim();
    const pw = String(form.get('password') ?? '');
    if (!id) return setError('아이디를 입력해주세요');
    if (!pw) return setError('비밀번호를 입력해주세요');
    const res = await login(id, pw);
    if (!res.ok) return setError(res.message);
    router.replace(next);
    return undefined;
  };

  return (
    <form onSubmit={submit} noValidate>
      <label htmlFor="login-id" className="sr-only">아이디</label>
      <input id="login-id" name="id" autoComplete="username" placeholder="아이디를 입력해주세요" className="field h-[54px]" />
      <label htmlFor="login-pw" className="sr-only">비밀번호</label>
      <input
        id="login-pw"
        name="password"
        type="password"
        autoComplete="current-password"
        placeholder="비밀번호를 입력해주세요"
        className="field mt-2.5 h-[54px]"
      />
      <div className="mt-3 flex justify-end gap-2 text-[13px] text-ink-2">
        <button type="button" onClick={() => setNotice('시연용 쇼핑몰이라 아이디 찾기는 지원하지 않아요.')}>아이디 찾기</button>
        <span aria-hidden="true" className="my-1 w-px bg-line" />
        <button type="button" onClick={() => setNotice('시연용 쇼핑몰이라 비밀번호 찾기는 지원하지 않아요.')}>비밀번호 찾기</button>
      </div>
      {error && <p role="alert" className="mt-3 text-[13px] text-sale">{error}</p>}
      {notice && <p role="status" className="mt-3 text-[13px] text-ink-2">{notice}</p>}
      <button type="submit" className="btn btn-primary mt-7 h-[54px] w-full">로그인</button>
      <Link href={`/member/signup?internalUrl=${encodeURIComponent(next)}`} className="btn btn-outline mt-2.5 h-[54px] w-full">회원가입</Link>

      <div className="mt-8 rounded-[4px] bg-wash px-4 py-3.5 text-[13px] leading-relaxed text-ink-2">
        <p className="font-medium text-ink">시연 계정</p>
        <p className="mt-0.5">아이디 <b className="font-semibold">cafe01</b> · 비밀번호 <b className="font-semibold">demo1234</b></p>
      </div>
    </form>
  );
}
