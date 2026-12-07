import { Suspense } from 'react';
import LoginForm from './LoginForm';
import HanLoginForm from '@/malls/hanbaguni/HanLoginForm';
import { IS_HANBAGUNI } from '@/mall/config';

export const metadata = { title: '로그인' };

export default function LoginPage() {
  if (IS_HANBAGUNI) {
    return (
      <div className="wrap bg-white">
        <Suspense>
          <HanLoginForm />
        </Suspense>
      </div>
    );
  }
  return (
    <div className="wrap">
      <div className="mx-auto w-full max-w-[340px] pb-10">
        <h1 className="page-title !pb-8">로그인</h1>
        <Suspense>
          <LoginForm />
        </Suspense>
      </div>
    </div>
  );
}
