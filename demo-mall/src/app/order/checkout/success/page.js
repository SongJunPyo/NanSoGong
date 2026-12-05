import { Suspense } from 'react';
import SuccessView from './SuccessView';

export const metadata = { title: '주문 완료' };

export default function SuccessPage() {
  return (
    <Suspense>
      <SuccessView />
    </Suspense>
  );
}
