import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Sparkles } from 'lucide-react'
import { Button, Card, P } from '@/components/common/ui'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import AiThinking from '@/components/common/AiThinking'
import { SalesAnalysisReport } from './SalesAnalysisDetails'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import { useSalesAnalysis } from '@/features/sales/queries'
import { salesDateRangeLabel } from '@/features/sales/analytics'
import {
  analysisDefaultRange, analysisPeriod, analysisView, jobProgressLabel,
} from '@/features/sales/salesAnalysisModel'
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
  // 오늘 날짜는 화면을 열 때 한 번만 정한다 (자정을 넘겨도 기간 · 쿼리 키가 렌더마다 바뀌지 않게)
  const [today] = useState(() => todayDateKey())
  const [range, setRange] = useState(() => analysisDefaultRange(today))
  const period = analysisPeriod(range, today)
  const clipped = Boolean(period) && period.to !== range.to

  return (
    <section aria-labelledby="sales-ai-analysis" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3 id="sales-ai-analysis" className="text-h2 font-bold text-ink">AI 원인 분석 · 운영 제안</h3>
        <SalesDateRange range={range} onChange={setRange} />
      </div>
      {period ? <AnalysisBody period={period} clipped={clipped} />
        : <Card tone="line"><P>오늘 매출은 아직 다 들어오지 않아 분석할 수 없어요. 어제까지의 기간을 골라 주세요.</P></Card>}
    </section>
  )
}

function AnalysisBody({ period, clipped }) {
  const { analysis, job, jobError, overdue, startError, starting, start, recheck } = useSalesAnalysis(period)
  const view = analysisView({ data: analysis.data, isLoading: analysis.isLoading, error: analysis.error, job, startError, jobError, overdue })
  const busy = starting || Boolean(view.running)

  return (
    <>
      <p className="text-caption text-ink-sub">
        분석 {salesDateRangeLabel(period)} · 비교 {salesDateRangeLabel({ from: period.compareFrom, to: period.compareTo })}.{clipped ? ' 오늘은 매출이 아직 다 들어오지 않아 어제까지 분석해요.' : ''} 서버가 계산한 매출 · 원가 · 비용으로 분석하고, 근무 · 가격 · 발주 · 쿠폰을 자동으로 바꾸지 않아요.
      </p>
      <div className="grid gap-2 sm:grid-cols-2">
        {view.kind !== 'result' && <Button onClick={start} disabled={busy || view.kind === 'loading' || view.kind === 'error' || job?.status === 'SUCCEEDED'}>
          <Sparkles size={17} className="mr-1.5" aria-hidden="true" />AI로 원인 분석하기
        </Button>}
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
      {view.kind === 'result' && <SalesAnalysisReport result={view.result} finishedAt={view.finishedAt} stale={view.stale} rerunning={busy} />}
    </>
  )
}
