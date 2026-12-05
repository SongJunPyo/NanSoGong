import { Suspense } from 'react';
import { Gowun_Batang } from 'next/font/google';
import Header from '@/components/Header';
import Footer from '@/components/Footer';
import './globals.css';

const gowun = Gowun_Batang({ weight: ['700'], subsets: ['latin'], variable: '--font-gowun', display: 'swap' });

export const metadata = {
  title: { default: '새벽곳간 - 내일 아침 문 앞에서 만나는 장보기', template: '%s - 새벽곳간' },
  description: '난소공 발주 기능 시연용 가상 쇼핑몰입니다. 실제 주문·결제는 일어나지 않습니다.',
  robots: { index: false, follow: false },
};

export default function RootLayout({ children }) {
  return (
    <html lang="ko" className={gowun.variable}>
      <head>
        <link
          rel="stylesheet"
          href="https://cdn.jsdelivr.net/gh/orioncactus/pretendard@v1.3.9/dist/web/variable/pretendardvariable-dynamic-subset.min.css"
        />
      </head>
      <body>
        <Suspense fallback={<div className="h-[180px]" />}>
          <Header />
        </Suspense>
        <main className="min-h-[60vh]">{children}</main>
        <Footer />
      </body>
    </html>
  );
}
