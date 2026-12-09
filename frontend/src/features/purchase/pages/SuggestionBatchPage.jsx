import { useEffect, useMemo, useState } from 'react'
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, P, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { EmptyState } from '@/components/ui/empty-state'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { useInventoryItemsById } from '@/features/inventory/queries'
import { ManualContactSheet, ManualResultSheet } from '@/features/purchase/components/ManualOrderSheets'
import {
  BATCH_PATH, arrivalText, batchChecked, batchClosedText, batchItemName, batchPlan, batchRow, candidateView, jobFailText, jobView, manualLines, parseBatch,
  batchResultNotice, forgetBatchItems, pickedCandidate, readBatchAltJobs, readBatchPicks,
} from '@/features/purchase/suggestionModel'
import {
  useCandidateNames, useCreateCheckout, useDecideSuggestion, useOpenPurchaseSuggestions, useOrderQueues, usePurchaseSuggestionsById, useSuggestionJobs,
} from '@/features/purchase/suggestionQueries'

const MALL_SETTINGS = '/settings/integrations/malls'

/**
 * 24-6 한 번에 주문하기 — 재고 관리 [AI 발주 추천]에서 품목 여러 개로 [주문하기]를 누른 뒤의 묶음 검토
 *   ?items=품목:j작업,품목:s제안 (batchPath). 이번에 고른 품목만 보여 준다 (발주 제안 목록의 다른 제안은 섞지 않는다)
 *   품목마다 고른 후보(없으면 추천 = 첫 후보)를 보여 주고 체크한다. 보류한 제안은 처음에 체크하지 않는다 (batchChecked)
 *   [발주 수정] → 발주 수정(24-7): 후보 고르기 · 수량 고치기 · 대안 추천 받기 · 보류 · 반려. 승인은 이 화면에서만 한다
 *     고른 후보 · 대안 탐색 작업은 sessionStorage 에 두고(readBatchPicks · readBatchAltJobs) 돌아와 이 화면이 새로 그려질 때 읽는다
 *     대안을 찾는 동안 그 품목은 찾는 중(주문 막음), 못 찾으면 원래 추천 그대로 + 안내, 찾으면 대안이 붙은 새 버전
 *   AI 가 아직 찾는 품목이 있으면 버튼을 막는다 (다 찾은 뒤 한 번에)
 *   [N개 승인하고 주문서 만들기]: 체크한 제안을 차례로 승인 → 쇼핑몰마다 주문서 하나씩 만들기 (서버 API 그대로)
 *     승인하지 못한 품목은 이유와 함께 이 화면에 남기고, 승인한 품목은 그대로 주문서로 보낸다
 *     주문서 1개 → 결제 화면(24-4), 2개 이상 → 발주 현황(26-0). 주문서 만들기 실패면 승인은 남고 연결 화면 · 주문 대기로
 *     단골 가게만 승인했으면 연락 시트 (24-1 과 같다)
 */
export default function SuggestionBatchPage() {
  const [params] = useSearchParams()
  const location = useLocation()
  const items = params.get('items')
  const entries = useMemo(() => parseBatch(items), [items])
  // 재고 관리에서 왔으면 그 화면으로 기록을 되돌리고, 주소로 바로 왔으면 재고 관리로
  const backTo = location.state?.fromInventory ? -1 : '/inventory'
  return (
    <Screen title="한 번에 주문하기" backTo={backTo}>
      {entries.length === 0 ? (
        <EmptyState kind="error" title="주문할 품목이 없어요" description="재고 관리의 [AI 발주 추천]에서 품목을 골라 주세요." action={<Button to="/inventory">재고 관리</Button>} />
      ) : (
        <Batch entries={entries} />
      )}
    </Screen>
  )
}

function Batch({ entries }) {
  const navigate = useNavigate()
  const open = useOpenPurchaseSuggestions()
  // 발주 수정(24-7)에서 [대안 추천 받기]로 시작한 작업 { 품목 번호: 작업 번호 }. 돌아와 이 화면이 새로 그려질 때 읽는다
  const [altJobs] = useState(() => readBatchAltJobs(typeof window === 'undefined' ? null : window.sessionStorage))
  const altJobOf = (entry) => altJobs[String(entry.itemId)]?.jobId ?? null
  const jobs = useSuggestionJobs([...entries.map((entry) => entry.jobId), ...entries.map(altJobOf)].filter(Boolean))
  const items = useInventoryItemsById(entries.map((entry) => entry.itemId))
  const names = useCandidateNames()
  const queues = useOrderQueues()
  const decide = useDecideSuggestion()
  const createCheckout = useCreateCheckout()
  const [toggled, setToggled] = useState(() => new Map())     // 사장님이 체크를 바꾼 품목 번호 → 체크 여부 (없으면 보류만 빼고 체크)
  // 발주 수정(24-7)에서 고른 후보. 그 화면에서 돌아오면 이 화면이 새로 그려지며 다시 읽는다
  const [picks] = useState(() => readBatchPicks(typeof window === 'undefined' ? null : window.sessionStorage))
  const [errors, setErrors] = useState({})                    // 승인하지 못한 품목 번호 → 서버 메시지
  const [notice, setNotice] = useState(null)                  // 승인 일부 실패 뒤 결과 안내 { text, tone, action } (토스트가 사라져도 남긴다)
  const [running, setRunning] = useState(false)
  const [manual, setManual] = useState(null)                  // 단골 가게 승인 뒤 { step, order, supplierName, contact }

  // 결정 전 목록에 없는 품목은 만든 제안(바로 만든 제안 · 끝난 작업의 제안)을 번호로 읽어 끝났는지 본다
  const openList = open.data ?? []
  const listed = (entry) => openList.some((suggestion) => Number(suggestion?.payload?.itemId) === entry.itemId)
  const madeId = (entry) => entry.suggestionId ?? (entry.jobId ? jobView(jobs.get(entry.jobId)?.data).suggestionId ?? null : null)
  const fetched = usePurchaseSuggestionsById(entries.filter((entry) => !listed(entry)).map(madeId).filter(Boolean))
  const rows = entries.map((entry) => {
    const id = madeId(entry)
    const alt = altJobs[String(entry.itemId)]
    const row = batchRow(entry, { open: openList, job: entry.jobId ? jobs.get(entry.jobId) : null, fetched: id ? fetched.get(id) : null, alt: alt ? { job: jobs.get(alt.jobId), suggestionId: alt.suggestionId } : null })
    const name = row.suggestion ? batchItemName(row.suggestion) : items[entry.itemId]?.data?.name ?? `품목 ${entry.itemId}`
    return { ...row, entry, name }
  })
  // 대안을 다 찾으면 새 버전(대안이 붙은 제안)이 생긴다: 결정 전 목록을 다시 읽어 그 버전을 보여 준다
  const altDone = entries.map(altJobOf).filter((jobId) => jobId && jobView(jobs.get(jobId)?.data).state !== 'running').length
  const refetchOpen = open.refetch
  useEffect(() => {
    if (altDone > 0) refetchOpen()
  }, [altDone, refetchOpen])

  const searching = rows.filter((row) => row.state === 'searching').length
  const chosen = rows.filter((row) => row.state === 'ready' && batchChecked(row, toggled) && row.suggestion.payload?.candidates?.length)
  const plan = batchPlan(chosen.map((row) => row.suggestion), names, queues.data, picks)
  const malls = plan.groups.filter((group) => !group.manual)
  const onlyManual = plan.groups.length > 0 && malls.length === 0

  const toggle = (row) => setToggled((prev) => new Map(prev).set(row.entry.itemId, !batchChecked(row, prev)))

  const orderAll = async () => {
    setRunning(true)
    setErrors({})
    setNotice(null)
    const approved = []
    const approvedRows = []
    const failed = {}
    for (const row of chosen) {
      try {
        const candidateId = pickedCandidate(row.suggestion, picks).candidateId
        approved.push(await decide.mutateAsync({ suggestionId: row.suggestion.suggestionId, decision: 'APPROVED', candidateId }))
        approvedRows.push(row)
      } catch (error) {
        failed[row.entry.itemId] = error.message
      }
    }
    // 승인한 품목은 이번 묶음이 끝났다: 고른 후보 · 대안 탐색 기록을 지운다
    forgetBatchItems(typeof window === 'undefined' ? null : window.sessionStorage, {
      itemIds: approvedRows.map((row) => row.entry.itemId),
      suggestionIds: approvedRows.map((row) => row.suggestion.suggestionId),
    })
    // 쇼핑몰 주문 대기마다 주문서 하나 (같은 쇼핑몰 품목은 같은 주문 대기에 모인다)
    const orders = [...new Map(approved.filter((result) => result.purchaseOrder?.orderMethod === 'BROWSER').map((result) => [result.purchaseOrder.id, result.purchaseOrder])).values()]
    const manualResults = approved.filter((result) => result.purchaseOrder?.orderMethod === 'MANUAL')
    const made = []
    const notMade = []
    for (const order of orders) {
      try {
        await createCheckout.mutateAsync(order.id)
        made.push(order)
      } catch (error) {
        notMade.push({ order, error })
      }
    }
    setRunning(false)

    const failedCount = Object.keys(failed).length
    if (failedCount > 0) {
      // 승인하지 못한 품목은 이 화면에 남긴다. 승인한 품목의 주문서는 그대로 만든다 (다 만들면 AI 도우미가 알린다)
      //   주문서를 만들지 못한 것(쇼핑몰 연결 필요 등)도 같은 안내에 넣어, 이 화면에 남아 있어도 알 수 있게 한다
      setErrors(failed)
      const result = batchResultNotice({
        approvedCount: approved.length,
        failedCount,
        madeCount: made.length,
        notMade: notMade.map(({ order, error }) => ({ supplierName: order.supplierName, code: error.code, message: error.message })),
      })
      setNotice(result)
      toast(result.text, { tone: result.tone })
      return
    }
    if (notMade.length > 0) {
      const auth = notMade.find(({ error }) => error.code === 'MALL_AUTH_REQUIRED')
      if (auth) {
        toast(`승인한 품목은 주문 대기에 담았어요. ${auth.order.supplierName ?? '쇼핑몰'} 연결이 필요해요`, { tone: 'info' })
        navigate(MALL_SETTINGS, { replace: true })
        return
      }
      toast(`승인은 됐지만 주문서를 만들지 못했어요. ${notMade[0].error.message} 주문 대기에서 [주문서 만들기]를 다시 눌러 주세요`, { tone: 'error' })
      navigate('/orders/queue', { replace: true })
      return
    }
    if (manualResults.length > 0) {
      if (made.length === 0 && new Set(manualResults.map((result) => result.purchaseOrder.id)).size === 1) {
        // 단골 가게만: 승인 직후 연락 시트 (주문 대기에 지금까지 모인 품목 전체로 연락한다)
        const last = manualResults[manualResults.length - 1]
        const group = plan.groups.find((row) => row.manual)
        const supplier = names.suppliers.find((row) => row.id === last.purchaseOrder.supplierId)
        setManual({ step: 'contact', order: last.purchaseOrder, supplierName: supplier?.name ?? group?.place ?? '단골 가게', contact: supplier?.contact ?? null })
        return
      }
      toast(`${made.length ? '주문서를 만들고 있어요. ' : ''}단골 가게 품목은 주문 대기에서 연락해 주세요`, { tone: 'info' })
      navigate('/orders/queue', { replace: true })
      return
    }
    if (made.length === 1) {
      navigate(`/orders/checkout?order=${made[0].id}`, { replace: true })
      return
    }
    toast(`주문서 ${made.length}개를 만들고 있어요. 다 만들면 알려 드릴게요`, { tone: 'info' })
    navigate('/orders', { replace: true })
  }

  return (
    <>
      <div className="flex flex-col gap-1">
        <P tone="ink">이번에 고른 {entries.length}개 품목이에요. 한 번에 승인하고 주문서까지 만들어요.</P>
        <P small>살 곳을 바꾸거나 수량을 고치려면 [발주 수정]을 눌러 주세요. 보류 · 반려도 거기서 해요.</P>
      </div>

      {notice && (
        <Card tone={notice.tone === 'error' ? 'amber' : 'line'}>
          <p role="alert" className="text-label text-ink">{notice.text}</p>
          {notice.action === 'mall' && <Button variant="outline" to={MALL_SETTINGS}>쇼핑몰 연결하기</Button>}
          {notice.action === 'queue' && <Button variant="outline" to="/orders/queue">주문 대기 보기</Button>}
        </Card>
      )}

      <ul className="flex flex-col gap-3" aria-label="이번에 고른 품목">
        {rows.map((row) => (
          <li key={row.entry.itemId}>
            <BatchRow row={row} names={names} picks={picks} checked={row.state === 'ready' && batchChecked(row, toggled)} error={errors[row.entry.itemId]} disabled={running} onToggle={() => toggle(row)} />
          </li>
        ))}
      </ul>

      <Card tone="line">
        {searching > 0 && <P tone="ink">{searching}개는 아직 살 곳을 찾고 있어요. 다 찾으면 한 번에 주문할 수 있어요.</P>}
        {malls.length > 1 && <P tone="ink">주문서가 {malls.length}개 생겨요 ({malls.map((group) => group.place).join(' · ')}).</P>}
        {malls.filter((group) => group.companions.length > 0).map((group) => (
          <P key={group.key} small>{group.place} 주문 대기의 {group.companions.join(' · ')}도 함께 주문돼요.</P>
        ))}
        <div className="flex items-baseline justify-between">
          <span className="text-label font-bold text-ink">선택한 {chosen.length}개 최대 금액</span>
          <span className="num text-h2 font-bold text-woori-deep">{won(plan.total)}원{plan.unpriced > 0 ? '+' : ''}</span>
        </div>
        <ButtonLoading loading={running} loadingText="승인하고 주문서를 요청하고 있어요" disabled={running || searching > 0 || chosen.length === 0} onClick={orderAll}>
          {chosen.length === 0 ? '주문할 품목을 골라 주세요' : onlyManual ? `${chosen.length}개 승인하고 연락하기` : `${chosen.length}개 승인하고 주문서 만들기`}
        </ButtonLoading>
        <P small>{onlyManual ? '단골 가게는 승인한 뒤 전화 · 문자로 주문해요.' : '결제는 주문서가 만들어진 뒤 쇼핑몰 화면에서 직접 해요. 배송비는 품목마다 따로 산 값이라 실제 금액은 같거나 적어요.'}</P>
      </Card>

      {manual && (
        <>
          <ManualContactSheet
            open={manual.step === 'contact'}
            supplierName={manual.supplierName}
            contact={manual.contact}
            lines={manualLines(manual.order)}
            onClose={() => {
              toast(`${manual.supplierName} 주문 대기에 담았어요. 연락한 뒤 결과를 입력해 주세요`, { tone: 'info' })
              navigate('/orders/queue', { replace: true })
            }}
            onResult={() => setManual((prev) => ({ ...prev, step: 'result' }))}
          />
          <ManualResultSheet
            open={manual.step === 'result'}
            purchaseOrderId={manual.order?.id}
            supplierName={manual.supplierName}
            lines={manualLines(manual.order)}
            onClose={() => setManual((prev) => ({ ...prev, step: 'contact' }))}
            onDone={() => navigate('/orders', { replace: true })}
          />
        </>
      )}
    </>
  )
}

/** 품목 한 줄: 준비됨(체크 + 고른 후보 + [발주 수정]) · 찾는 중 · 찾지 못함 · 이미 끝남 */
function BatchRow({ row, names, picks, checked, error, disabled, onToggle }) {
  if (row.state !== 'ready') {
    const searchingText = row.alternatives ? '대신 살 다른 상품을 찾고 있어요' : '살 곳을 찾고 있어요'
    const text = row.state === 'searching' ? searchingText : row.state === 'failed' ? jobFailText(row.errorCode).title : batchClosedText(row.status)
    return (
      <section aria-label={row.name} className="flex items-center gap-3 rounded-input bg-surface-muted p-4">
        {row.state === 'searching' && <span className="size-4 shrink-0 animate-spin rounded-full border-2 border-woori-tint border-t-woori-deep" aria-hidden="true" />}
        <div className="flex min-w-0 flex-col gap-0.5">
          <span className="text-body font-bold text-ink-sub">{row.name}</span>
          <span role={row.state === 'searching' ? 'status' : undefined} className={`text-caption ${row.state === 'failed' ? 'text-danger' : 'text-ink-sub'}`}>{text}</span>
        </div>
      </section>
    )
  }
  const candidate = pickedCandidate(row.suggestion, picks)
  const view = candidate ? candidateView(candidate, names) : null
  const recommended = candidate?.candidateId === row.suggestion.payload?.candidates?.[0]?.candidateId
  return (
    <section aria-label={row.name} className={`flex flex-col gap-2 rounded-input p-4 ${checked ? 'bg-woori-tint/60 ring-1 ring-woori-blue/40' : 'bg-surface-muted'}`}>
      <div className="flex items-center gap-2.5">
        <label className="flex min-w-0 flex-1 cursor-pointer items-center gap-2.5">
          <input type="checkbox" checked={checked} disabled={disabled || !view} onChange={onToggle} aria-label={`${row.name} 주문하기`} className="size-5 shrink-0 accent-woori-deep" />
          <span className="truncate text-body font-bold text-ink">{row.name}</span>
          {view && !recommended && <Pill tone="blue">고른 후보</Pill>}
          {view?.altReason && <Pill tone="gray">대안</Pill>}
          {row.suggestion.status === 'ON_HOLD' && <Pill tone="amber">보류 중</Pill>}
        </label>
        <Link
          to={`${BATCH_PATH}/${row.suggestion.suggestionId}`}
          state={{ fromBatch: true }}
          className="shrink-0 rounded-md px-2 py-1 text-caption font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"
        >
          발주 수정 ›
        </Link>
      </div>
      {view ? (
        <>
          <p className="text-label text-ink">{view.place} · {view.productName} × {view.qty.toLocaleString('ko-KR')}</p>
          {view.altReason && <p className="text-caption text-warning">{view.altReason}</p>}
          <div className="flex items-baseline justify-between text-label">
            <span className="text-ink-sub">{arrivalText(view.expectedArrival)}</span>
            <span className="num font-bold text-woori-deep">{view.total === null ? '금액 미정' : `${won(view.total)}원`}</span>
          </div>
        </>
      ) : (
        <p className="text-caption text-ink-sub">후보가 없어요. [발주 수정]에서 반려해 주세요.</p>
      )}
      {row.altFailed !== undefined && <p className="text-caption text-ink-sub">{jobFailText(row.altFailed, { alternatives: true }).title}. 주 거래처 추천으로 주문할 수 있어요.</p>}
      {error && <p role="alert" className="text-caption text-danger">{error}</p>}
    </section>
  )
}
