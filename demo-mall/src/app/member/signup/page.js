import { Suspense } from 'react';
import SignupForm from './SignupForm';

export const metadata = { title: '회원가입' };

export default function SignupPage() {
  return (
    <div className="wrap">
      <div className="mx-auto w-full max-w-[460px] pb-10">
        <h1 className="page-title !pb-8">회원가입</h1>
        <Suspense>
          <SignupForm />
        </Suspense>
      </div>
    </div>
  );
}
