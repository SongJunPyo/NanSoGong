import { Suspense } from 'react';
import { Black_Han_Sans, Gowun_Batang, Manrope } from 'next/font/google';
import Header from '@/components/Header';
import Footer from '@/components/Footer';
import HanHeader from '@/malls/hanbaguni/HanHeader';
import HanFooter from '@/malls/hanbaguni/HanFooter';
import { IS_HANBAGUNI, MALL } from '@/mall/config';
import './globals.css';

const gowun = Gowun_Batang({ weight: ['700'], subsets: ['latin'], variable: '--font-gowun', display: 'swap' });
const blackHan = Black_Han_Sans({ weight: ['400'], subsets: ['latin'], variable: '--font-blackhan', display: 'swap' });
const manrope = Manrope({ subsets: ['latin'], variable: '--font-manrope', display: 'swap' });

const FONT_CSS = IS_HANBAGUNI
  ? 'https://cdn.jsdelivr.net/gh/sun-typeface/SUIT@2/fonts/variable/woff2/SUIT-Variable.css'
  : 'https://cdn.jsdelivr.net/gh/orioncactus/pretendard@v1.3.9/dist/web/variable/pretendardvariable-dynamic-subset.min.css';

export const metadata = {
  title: { default: `${MALL.name} - ${MALL.tagline}`, template: `%s - ${MALL.name}` },
  description: '난소공 발주 기능 시연용 가상 쇼핑몰입니다. 실제 주문·결제는 일어나지 않습니다.',
  robots: { index: false, follow: false },
};

export default function RootLayout({ children }) {
  const fontVars = IS_HANBAGUNI ? `${blackHan.variable} ${manrope.variable}` : gowun.variable;
  const SiteHeader = IS_HANBAGUNI ? HanHeader : Header;
  const SiteFooter = IS_HANBAGUNI ? HanFooter : Footer;
  return (
    <html lang="ko" data-mall={MALL.id} className={fontVars}>
      <head>
        <link rel="stylesheet" href={FONT_CSS} />
      </head>
      <body>
        <Suspense fallback={<div className="h-[180px]" />}>
          <SiteHeader />
        </Suspense>
        <main className="min-h-[60vh]">{children}</main>
        <SiteFooter />
      </body>
    </html>
  );
}
