import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,
  // 저장소 맨 위에도 package-lock.json 이 있어서, 이 폴더를 기준으로 삼도록 지정한다
  turbopack: { root: dirname(fileURLToPath(import.meta.url)) },
  // 컨테이너 실행기(docker compose --profile executor)의 브라우저가 host.docker.internal 로 연다.
  // 개발 서버가 이 주소의 화면 리소스(/_next) 요청을 막지 않게 한다 (개발 서버에만 적용, #516)
  allowedDevOrigins: ['host.docker.internal'],
  // 로컬에서 두 쇼핑몰을 동시에 띄울 수 있게 빌드 폴더를 나눈다 (Vercel은 기본 폴더 사용)
  ...(process.env.NEXT_PUBLIC_MALL === 'hanbaguni' && !process.env.VERCEL ? { distDir: '.next-hanbaguni' } : {}),
};

export default nextConfig;
