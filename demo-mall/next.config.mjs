import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,
  // 저장소 맨 위에도 package-lock.json 이 있어서, 이 폴더를 기준으로 삼도록 지정한다
  turbopack: { root: dirname(fileURLToPath(import.meta.url)) },
  // 로컬에서 두 쇼핑몰을 동시에 띄울 수 있게 빌드 폴더를 나눈다 (Vercel은 기본 폴더 사용)
  ...(process.env.NEXT_PUBLIC_MALL === 'hanbaguni' && !process.env.VERCEL ? { distDir: '.next-hanbaguni' } : {}),
};

export default nextConfig;
