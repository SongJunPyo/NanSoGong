import { useState } from 'react'
import { Link } from 'react-router-dom'
import { CircleAlert, Sparkles } from 'lucide-react'
import { Button, Card, H2, P, Pill } from '@/components/common/ui'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import AiThinking from '@/components/common/AiThinking'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import { useSalesAnalysis } from '@/features/sales/queries'
import { salesDateRangeLabel } from '@/features/sales/analytics'
import {
  actionLink, actionTypeLabel, analysisPeriod, analysisView, causeKind, formatAnalysisAsOf, formatAnalysisFinishedAt, jobProgressLabel, missingLabels,
  suggestionStatusLabel,
} from '@/features/sales/salesAnalysisModel'
import { cashflowDefaultRange } from '@/utils/cashflow'
import { todayDateKey } from '@/utils/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/**
 * 매출 AI 원인 분석 · 운영 제안 (#215, UF-18). 서버에 저장된 분석 결과만 보여 준다 (시연 자료 · 고정 문구 없음).
 * 분석은 운영 분석 작업으로 만들고(POST …/agent/sales-analysis), 진행은 작업 조회로 본다. 결과는 승인 없이 보여 주기만 한다.
 */
export default function SalesAiAnalysisSection() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  if (!memberId) return <Card><P>로그인 후 AI 원인 분석을 볼 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
  if (!storeId) return <Card><P>분석할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
  // 회원 · 세션 · 매장이 바뀌면 기간 · 진행 중 표시를 처음부터 다시 시작한다
  return <AnalysisContent key={`${memberId}:${epoch}:${storeId}`} />
}

function AnalysisContent() {
  const [range, setRange] = useState(cashflowDefaultRange)
  // 오늘 날짜는 화면을 열 때 한 번만 정한다 (자정을 넘겨도 기간 · 쿼리 키가 렌더마다 바뀌지 않게)
  const [today] = useState(() => todayDateKey())
  const period = analysisPeriod(range, today)
  const { analysis, job, jobError, overdue, startError, starting, start, recheck } = useSalesAnalysis(period)
  const view = analysisView({ data: analysis.data, isLoading: analysis.isLoading, error: analysis.error, job, startError, jobError, overdue })
  const busy = starting || Boolean(view.running)

  return (
    <section aria-labelledby="sales-ai-analysis" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3 id="sales-ai-analysis" className="text-h2 font-bold text-ink">AI 원인 분석 · 운영 제안</h3>
        <SalesDateRange range={range} onChange={setRange} />
      </div>
      <p className="text-caption text-ink-sub">
        분석 {salesDateRangeLabel(period)} · 비교 {salesDateRangeLabel({ from: period.compareFrom, to: period.compareTo })}. 서버가 계산한 매출 · 원가 · 비용으로 분석하고, 근무 · 가격 · 발주 · 쿠폰을 자동으로 바꾸지 않아요.
      </p>
      <div className="grid gap-2 sm:grid-cols-2">
        <Button onClick={start} disabled={busy || view.kind === 'loading'}>
          <Sparkles size={17} className="mr-1.5" aria-hidden="true" />{view.kind === 'result' ? '다시 분석하기' : 'AI로 원인 분석하기'}
        </Button>
        <Button variant="outline" to="/orders/recommendation">매출 기반 AI 발주 추천 보기 ›</Button>
      </div>

      {busy && (
        <Card tone="tint" gap="gap-2" pad="p-4">
          <AiThinking state="solving" size={20} label={jobProgressLabel(view.running)} showLabel />
          <p className="text-caption text-ink-sub">보통 1분 안에 끝나요. 이 화면을 나가도 분석은 계속돼요.{view.kind === 'result' ? ' 끝나기 전까지 아래 이전 결과를 보여 줘요.' : ''}</p>
        </Card>
      )}
      {view.lost && !busy && (
        <Card tone="warn" gap="gap-2" pad="p-4">
          <InlineError>{view.lost}</InlineError>
          <button type="button" onClick={recheck} className="min-h-11 self-start rounded-input border border-line bg-white px-3 font-bold text-woori-deep">다시 확인</button>
        </Card>
      )}
      {view.failure && !busy &&<Card tone="warn" gap="gap-1" pad="p-4"><InlineError>{view.failure}</InlineError>{view.kind === 'result' && <p className="text-caption text-ink-sub">아래는 이전 분석 결과예요.</p>}</Card>}

      {view.kind === 'loading' && <Card><Spinner showLabel label="AI 분석 결과를 불러오고 있어요" /></Card>}
      {view.kind === 'error' && (
        <Card tone="warn">
          <InlineError>{view.message}</InlineError>
          <button type="button" onClick={() => analysis.refetch()} className="min-h-11 rounded-input border border-line bg-white px-3 font-bold text-woori-deep">다시 조회</button>
        </Card>
      )}
      {view.kind === 'empty' && !busy && <Card tone="line"><P>이 기간은 아직 AI 분석 결과가 없어요. 위 버튼으로 분석해 보세요.</P></Card>}
      {view.kind === 'result' && <AnalysisResult result={view.result} finishedAt={view.finishedAt} stale={view.stale} rerunning={busy} />}
    </section>
  )
}

function AnalysisResult({ result, finishedAt, stale, rerunning }) {
  const missing = missingLabels(result.missing)
  return (
    <div className="flex flex-col gap-3">
      {stale && (
        <Card tone="amber" gap="gap-1" pad="p-4">
          <p className="flex items-start gap-2 text-label font-bold text-ink"><CircleAlert size={16} aria-hidden="true" className="mt-0.5 shrink-0 text-warning" />분석한 뒤 매출 · 비용 자료가 바뀌었어요</p>
          <p className="pl-6 text-caption text-ink-sub">{rerunning ? '새 분석이 끝나면 지금 자료로 바뀌어요.' : '지금 자료로 보려면 다시 분석해 주세요.'}</p>
        </Card>
      )}

      <Card tone="line" gap="gap-2.5" pad="p-4 sm:p-5">
        <H2>원인 분석</H2>
        {result.causes.length === 0 ? <P>설명할 만한 변화를 찾지 못했어요.</P> : result.causes.map((cause, index) => {
          const kind = causeKind(cause.kind)
          // 원인에는 서버 id 가 없다. 같은 문구가 두 번 와도 겹치지 않게 순서를 섞는다
          return (
            <Card key={`${index}:${cause.kind}:${cause.observed}`} tone={kind.tone} gap="gap-1" pad="p-4">
              <Pill tone={cause.kind === 'OBSERVED' ? 'blue' : 'gray'}>{kind.label}</Pill>
              <p className="text-body font-bold text-ink">{cause.observed}</p>
              <p className="text-caption text-ink-sub">{cause.basis}</p>
            </Card>
          )
        })}
      </Card>

      <Card tone="line" gap="gap-2.5" pad="p-4 sm:p-5">
        <H2>매출에 따른 운영 제안</H2>
        {result.actions.length === 0 ? <P>지금 권할 운영 제안이 없어요.</P> : result.actions.map((action, index) => {
          const link = actionLink(action)
          const status = suggestionStatusLabel(action.suggestionStatus)
          return (
            <Card key={`${index}:${action.type}:${action.title}`} tone="line" gap="gap-1.5" pad="p-4">
              <div className="flex flex-wrap gap-1.5"><Pill tone="deep">{actionTypeLabel(action.type)}</Pill>{status && <Pill tone="gray">{status}</Pill>}</div>
              <p className="text-body font-bold text-ink">{action.title}</p>
              <p className="text-caption text-ink-sub">{action.reason}</p>
              {link && <Link to={link.to} className="min-h-11 self-start content-center rounded-lg px-1 text-label font-bold text-woori-deep hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue">{link.label} ›</Link>}
            </Card>
          )
        })}
        <p className="text-caption text-ink-sub">AI 제안은 참고용이에요. 발주 · 프로모션 · 메뉴는 각 화면에서 사장님이 확인하고 정해요.</p>
      </Card>

      {missing.length > 0 && (
        <Card tone="amber" gap="gap-1.5" pad="p-4">
          <p className="text-label font-bold text-ink">분석에 부족했던 자료</p>
          <ul className="flex list-disc flex-col gap-1 pl-5 text-caption text-ink-sub">{missing.map((line) => <li key={line}>{line}</li>)}</ul>
          <Link to="/sales/costs/manage" className="min-h-11 self-start content-center text-label font-bold text-woori-deep hover:underline">비용 관리 · 월별 확인 ›</Link>
        </Card>
      )}
      <p className="text-caption text-ink-sub">{[finishedAt && formatAnalysisFinishedAt(finishedAt), formatAnalysisAsOf(result.dataAsOf)].filter(Boolean).join(' · ')}. 관측된 변화를 정리한 것이며 원인이나 효과를 확정하지 않아요.</p>
    </div>
  )
}
