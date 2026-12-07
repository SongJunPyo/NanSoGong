import { useCallback, useEffect, useRef } from 'react'
import { useNavigate } from 'react-router-dom'
import { Sheet } from '@/components/ui/sheet'
import { Button } from '@/components/common/ui'
import { toast } from '@/components/ui/toast'
import { usePurchaseNeed, useSuppliers } from '@/features/inventory/queries'
import { telHref } from '@/features/inventory/orderMethod'
import { skipText, startOutcome } from '@/features/purchase/suggestionModel'
import { useStartSuggestion } from '@/features/purchase/suggestionQueries'

/**
 * 재고 부족 품목의 [발주 신청] (#466, #457 결정 3). 열리면 바로 AI 발주 제안을 시작한다 (POST …/suggestion-jobs).
 *   열린 제안(검토 대기 · 보류)이 있으면 → 그 제안 화면 (24-1)
 *   새로 시작했거나 진행 중이면 → AI 가 후보를 찾는 화면 (24-2)
 *   단골 가게(#423)는 서버가 AI 없이 바로 제안을 만들어 suggestionId 를 준다 → 그 제안 화면 (24-1)
 *   제안을 만들지 않는 품목(필요량 없음 · 주요 거래처 없음)이면 → 이 시트에 사유와 할 일
 * 같은 품목을 다시 눌러도 서버가 같은 작업 · 제안을 돌려주므로 두 번 만들어지지 않는다.
 * @param row 재고 현황 줄 (닫혀 있으면 null)
 */
export default function OrderRequestSheet({ row, onClose }) {
  return row ? <RequestSheet key={row.itemId} row={row} onClose={onClose} /> : null
}

function RequestSheet({ row, onClose }) {
  const navigate = useNavigate()
  const start = useStartSuggestion()
  const asked = useRef(false)
  const outcome = start.data ? startOutcome(start.data, row.itemId) : null

  // 발주 신청 — 처음 열 때와 [다시 시도]가 같이 쓴다. 제안 · 작업이 오면 그 화면으로, 건너뛴 품목은 이 시트에 남는다
  const request = useCallback(() => {
    start.mutate(row.itemId, {
      onSuccess: (data) => {
        const next = startOutcome(data, row.itemId)
        if (next.kind === 'suggestion') {
          onClose()
          navigate(`/orders/recommendation/${next.suggestionId}`)
        } else if (next.kind === 'job') {
          onClose()
          navigate(`/orders/recommendation/jobs/${next.jobId}?item=${encodeURIComponent(row.name)}`)
        }
      },
    })
  }, [start, row, onClose, navigate])

  useEffect(() => {
    if (asked.current) return
    asked.current = true
    request()
  }, [request])

  const waiting = start.isPending || outcome?.kind === 'suggestion' || outcome?.kind === 'job'
  return (
    <Sheet
      open
      onOpenChange={(open) => !open && onClose()}
      title={`${row.name} 발주 신청`}
      description={waiting ? 'AI가 살 곳과 수량을 찾도록 맡기고 있어요.' : undefined}
      footer={
        <Button variant="outline" onClick={onClose}>
          닫기
        </Button>
      }
    >
      {waiting ? (
        <p role="status" className="py-6 text-center text-label text-ink-sub">발주 제안을 준비하고 있어요</p>
      ) : start.isError ? (
        <div className="flex flex-col gap-3">
          <p role="alert" className="text-label text-danger">{start.error.message}</p>
          <Button onClick={request}>다시 시도</Button>
        </div>
      ) : outcome?.kind === 'skipped' ? (
        <Skipped row={row} reason={outcome.reason} needReasons={outcome.needReasons} onClose={onClose} />
      ) : (
        <p role="alert" className="text-label text-danger">발주 신청 결과를 확인하지 못했어요. 잠시 뒤 다시 눌러 주세요.</p>
      )}
    </Sheet>
  )
}

/** 제안을 만들지 않은 품목: 사유 + 할 일 (품목 수정 · 단골 가게 전화) */
function Skipped({ row, reason, needReasons, onClose }) {
  const navigate = useNavigate()
  const need = usePurchaseNeed(row.itemId, { enabled: reason === 'MANUAL_SUPPLIER' })
  const suppliers = useSuppliers()
  const supplier = suppliers.data?.find((entry) => entry.id === need.data?.supplierId)
  const phone = supplier?.contact ? telHref(supplier.contact) : null
  const fixable = reason === 'NO_SUPPLIER' || needReasons.includes('NO_PACK_SIZE')

  return (
    <div className="flex flex-col gap-3">
      <p className="text-body text-ink">{skipText(reason, needReasons)}</p>
      {reason === 'MANUAL_SUPPLIER' && supplier && (
        <p className="text-label text-ink-sub">
          {supplier.name}
          {supplier.contact ? ` · ${supplier.contact}` : ''}
        </p>
      )}
      {phone && (
        <a
          href={phone}
          className="inline-flex h-11 w-full items-center justify-center rounded-button bg-woori-deep px-4 text-label font-bold text-white"
        >
          {supplier.name}에 전화하기
        </a>
      )}
      {reason === 'MANUAL_SUPPLIER' && (
        // 단골 가게 품목의 온라인 대안 찾기는 서버가 #423 전까지 받지 않는다
        <Button variant="outline" onClick={() => toast('단골 가게 품목의 대안 탐색은 준비 중이에요', { tone: 'info' })}>
          대안 탐색
        </Button>
      )}
      {fixable && (
        <Button
          variant="outline"
          onClick={() => {
            onClose()
            navigate(`/inventory/items/${row.itemId}/edit`)
          }}
        >
          품목 수정으로 가기
        </Button>
      )}
    </div>
  )
}
