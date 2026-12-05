import HanLogo from '@/malls/hanbaguni/HanLogo';
import { IS_HANBAGUNI } from '@/mall/config';

// 새벽곳간 워드마크: 초승달 + 고운바탕 글자 (한바구니로 빌드하면 한바구니 로고)
export default function Logo({ size = 'md' }) {
  if (IS_HANBAGUNI) return <HanLogo size={size} />;
  const big = size === 'md';
  return (
    <span className="inline-flex items-center gap-2 text-brand">
      <svg viewBox="0 0 32 32" width={big ? 34 : 26} height={big ? 34 : 26} aria-hidden="true">
        <rect x="1" y="1" width="30" height="30" rx="8" fill="currentColor" />
        <path d="M20.5 8.5a8.5 8.5 0 100 15 7 7 0 010-15z" fill="#fff" />
        <circle cx="23" cy="11" r="1.4" fill="#F4D58D" />
      </svg>
      <span className={`font-display font-bold tracking-[-0.04em] ${big ? 'text-[26px]' : 'text-[20px]'}`}>새벽곳간</span>
    </span>
  );
}
