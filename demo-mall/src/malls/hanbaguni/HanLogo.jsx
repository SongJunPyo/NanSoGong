// 한바구니 워드마크: 장바구니 손잡이 모양 + 검은고딕 글자
export default function HanLogo({ size = 'md' }) {
  const big = size === 'md';
  return (
    <span className="inline-flex items-center gap-1.5 text-brand">
      <svg viewBox="0 0 32 32" width={big ? 32 : 24} height={big ? 32 : 24} aria-hidden="true">
        <path d="M9 12a7 7 0 0114 0" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" />
        <path d="M4 12h24l-2.6 13.2A3 3 0 0122.5 28h-13a3 3 0 01-2.9-2.8z" fill="currentColor" />
        <path d="M11 17v6M16 17v6M21 17v6" stroke="#fff" strokeWidth="2" strokeLinecap="round" />
      </svg>
      <span className={`font-display leading-none tracking-[-0.02em] ${big ? 'text-[27px]' : 'text-[20px]'}`}>한바구니</span>
    </span>
  );
}
