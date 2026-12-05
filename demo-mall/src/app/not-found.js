import Link from 'next/link';

export default function NotFound() {
  return (
    <div className="wrap py-32 text-center">
      <h1 className="text-[22px] font-semibold">페이지를 찾을 수 없어요</h1>
      <p className="mt-3 text-[15px] text-ink-2">주소가 바뀌었거나 판매가 끝난 상품일 수 있어요.</p>
      <Link href="/main" className="btn btn-primary mt-8 h-12 px-8 text-[15px]">홈으로 가기</Link>
    </div>
  );
}
