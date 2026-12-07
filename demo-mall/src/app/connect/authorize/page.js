import { Suspense } from 'react';
import AuthorizeView from './AuthorizeView';

export const metadata = { title: '난소공과 연결하기' };

export default function AuthorizePage() {
  return (
    <div className="wrap">
      <Suspense>
        <AuthorizeView />
      </Suspense>
    </div>
  );
}
