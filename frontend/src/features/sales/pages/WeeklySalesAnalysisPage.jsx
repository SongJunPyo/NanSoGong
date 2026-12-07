import { Link, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, P } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { SalesAnalysisReport } from '../components/SalesAnalysisDetails'
import { salesDateRangeLabel } from '../analytics'
import { useWeeklyAnalysis } from '../useWeeklyAnalysis'
import { useStoreScope } from '@/hooks/useStoreScope'
import { WEEKLY_STATUS } from '../weekly-analysis-queries'

export default function WeeklySalesAnalysisPage() {
  const scope = useStoreScope()
  const query = useWeeklyAnalysis()
  const [params] = useSearchParams()
  const data = query.data
  const analysis = data?.analysis
  const expected = params.get('resultJobId')
  const versionChanged = expected && analysis && expected !== String(analysis.resultJobId)
  return <Screen title="주간 AI 매출 분석" wide compact>
    {!scope.memberId || !scope.storeId ? <Card><P>로그인 후 매장을 선택해 주세요.</P><Link to="/" className="font-bold text-woori-blue">홈으로</Link></Card>
      : query.isPending ? <Card><P>주간 분석을 조회하고 있어요.</P></Card>
        : query.isError ? <Card><InlineError>{query.error.message}</InlineError><button type="button" onClick={() => query.refetch()} className="min-h-11 font-bold text-woori-blue">다시 조회</button></Card>
          : <>
            <Card tone="tint" pad="p-4" gap="gap-2">
              <p className="text-label font-bold text-ink">{WEEKLY_STATUS[data?.status]}</p>
              {data?.targetPeriod && <p className="text-caption text-ink-sub">분석 대상 {salesDateRangeLabel(data.targetPeriod)}</p>}
              {data?.nextRetryAt && <p className="text-caption text-ink-sub">{new Date(data.nextRetryAt).toLocaleString('ko-KR', { timeZone: 'Asia/Seoul', month: 'numeric', day: 'numeric', hour: 'numeric', minute: '2-digit' })} 이후 자동으로 다시 시도해요.</p>}
              {data?.fallbackToPreviousResult && <p className="text-caption text-ink-sub">이번 주 결과가 없어 이전 주의 성공 결과를 표시해요.</p>}
              {versionChanged && <p role="status" className="text-caption text-ink-sub">선택한 알림 이후 새 분석이 도착했어요. 최신 결과를 표시해요.</p>}
            </Card>
            {analysis?.result && <>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h2 className="text-label font-bold text-ink">{salesDateRangeLabel(analysis.result.period)}</h2>
                <Link to="/settings/notifications" className="min-h-8 content-center text-caption font-bold text-woori-blue">수신 설정</Link>
              </div>
              {analysis.result.comparePeriod && <p className="text-caption text-ink-sub">비교 {salesDateRangeLabel(analysis.result.comparePeriod)}</p>}
              {!analysis.result.causes.length && !analysis.result.actions.length ? <Card><P>현재 수신 설정에 해당하는 원인·제안이 없어요.</P></Card>
                : <SalesAnalysisReport result={analysis.result} finishedAt={analysis.resultFinishedAt} stale={analysis.stale} />}
            </>}
            {!analysis?.result && <Link to="/settings/notifications" className="min-h-11 content-center font-bold text-woori-blue">분류별 수신 설정</Link>}
          </>}
  </Screen>
}
