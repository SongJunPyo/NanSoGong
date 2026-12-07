import { Suspense } from 'react';
import ProcessView from './ProcessView';

export const metadata = { title: '결제 진행' };

export default async function ProcessPage({ params }) {
  const { method } = await params;
  return (
    <Suspense>
      <ProcessView method={method} />
    </Suspense>
  );
}
