'use client';

import { useRouter, useSearchParams } from 'next/navigation';
import { useState } from 'react';
import { useMall } from '@/lib/store';

const FIELDS = [
  { name: 'loginId', label: '아이디', placeholder: '아이디를 입력해주세요', autoComplete: 'username' },
  { name: 'password', label: '비밀번호', placeholder: '비밀번호를 입력해주세요', type: 'password', autoComplete: 'new-password' },
  { name: 'name', label: '이름', placeholder: '이름(매장명)을 입력해주세요', autoComplete: 'name' },
  { name: 'phone', label: '휴대폰', placeholder: '숫자만 입력해주세요', autoComplete: 'tel' },
  { name: 'email', label: '이메일', placeholder: '예: cafe@example.com', type: 'email', autoComplete: 'email' },
];

export default function SignupForm() {
  const router = useRouter();
  const params = useSearchParams();
  const signup = useMall((s) => s.signup);
  const login = useMall((s) => s.login);
  const [error, setError] = useState('');

  const submit = (e) => {
    e.preventDefault();
    const form = Object.fromEntries(new FormData(e.currentTarget).entries());
    const empty = FIELDS.find((f) => !String(form[f.name] ?? '').trim());
    if (empty) return setError(`${empty.label}을(를) 입력해주세요`);
    const res = signup(form);
    if (!res.ok) return setError(res.message);
    login(form.loginId, form.password);
    const next = params.get('internalUrl');
    router.replace(next && next.startsWith('/') && !next.startsWith('//') ? next : '/mypage/address');
    return undefined;
  };

  return (
    <form onSubmit={submit} noValidate className="border-t border-ink/80 pt-4">
      {FIELDS.map((f) => (
        <div key={f.name} className="flex flex-col gap-2 py-2.5 sm:flex-row sm:items-center">
          <label htmlFor={`su-${f.name}`} className="w-[110px] shrink-0 text-[14px] font-medium">
            {f.label}<span className="text-sale">*</span>
          </label>
          <input id={`su-${f.name}`} name={f.name} type={f.type ?? 'text'} placeholder={f.placeholder} autoComplete={f.autoComplete} className="field" />
        </div>
      ))}
      {error && <p role="alert" className="mt-2 text-[13px] text-sale">{error}</p>}
      <p className="mt-4 text-[12px] leading-relaxed text-ink-3">
        시연용 쇼핑몰이에요. 실제 이름 · 연락처 대신 가상의 정보를 입력해 주세요. 입력한 정보는 이 브라우저에만 저장돼요.
      </p>
      <button type="submit" className="btn btn-primary mx-auto mt-8 flex h-[54px] w-[240px]">가입하기</button>
    </form>
  );
}
