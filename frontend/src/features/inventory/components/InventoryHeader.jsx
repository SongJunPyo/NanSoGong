import { Link } from 'react-router-dom'
import { Plus } from 'lucide-react'

/**
 * 재고 세 화면(재고 관리 · 발주 목록 · 입고 확인)의 제목 줄 — 메뉴 화면(MenuPage)과 같은 모양
 *   왼쪽: 제목 + '시연 데이터' 표시 + 한 줄 설명(앱에서는 숨김) · 오른쪽: 이 화면의 주요 행동 하나
 * @param action { to, label } — 있으면 오른쪽 파란 버튼 (예: + 품목 추가)
 * @param demo   목업 화면이면 '시연 데이터' 표시 (실제 서버를 쓰는 재고 관리는 false)
 */
export default function InventoryHeader({ title, description, action, demo = true }) {
  return (
    <div className="flex flex-wrap items-start justify-between gap-3">
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2">
          <h2 className="text-h1 font-bold tracking-tight text-ink">{title}</h2>
          {demo && <span className="rounded-md bg-surface-muted px-2 py-1 text-caption font-bold text-ink-sub">시연 데이터</span>}
        </div>
        {description && <p className="mt-1 hidden text-label text-ink-sub sm:block">{description}</p>}
      </div>
      {action && (
        <Link
          to={action.to}
          className="inline-flex min-h-11 shrink-0 items-center gap-1.5 rounded-input bg-woori-deep px-4 text-label font-bold text-white hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue"
        >
          <Plus size={18} aria-hidden="true" />
          {action.label}
        </Link>
      )}
    </div>
  )
}
