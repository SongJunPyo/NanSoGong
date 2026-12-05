import { Suspense } from 'react';
import LoginForm from './LoginForm';

export const metadata = { title: '로그인' };

export default function LoginPage() {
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
