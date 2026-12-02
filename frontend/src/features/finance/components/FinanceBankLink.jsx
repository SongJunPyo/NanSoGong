import { ExternalLink } from 'lucide-react'

// 우리은행 공식 기업 대출 상품 목록. 예시 금액·매장 정보·인증값은 전달하지 않는다.
const WOORI_LOANS_URL = 'https://smbiz.wooribank.com/nsb/woori?withyou=NBPRD0007'

export default function FinanceBankLink({ children = '대출 상품 살펴보기' }) {
  return <a href={WOORI_LOANS_URL} target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" className="inline-flex min-h-[52px] w-full items-center justify-center gap-2 rounded-button bg-woori-deep px-4 py-3 text-base font-bold text-white transition active:scale-[.98] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">
    {children}<ExternalLink size={16} aria-hidden="true" className="shrink-0" /><span className="sr-only"> (우리은행 공식 사이트, 새 창)</span>
  </a>
}
