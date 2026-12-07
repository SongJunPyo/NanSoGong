import { useEffect, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Card, Toggle } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import * as api from '@/api/weekly-analysis'
import { ANALYSIS_CATEGORIES, analysisSettingsKey, weeklyAnalysisKey } from '@/features/sales/weekly-analysis-queries'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

const sameScope = (scope) => useAuthStore.getState().user?.memberId === scope.memberId
  && useAuthStore.getState().sessionEpoch === scope.sessionEpoch && useStoreSelection.getState().storeId === scope.storeId

/** 회원·세션·매장별 입력을 나누고 저장 성공 후에만 공유 캐시를 갱신한다. */
export default function WeeklyAnalysisSettings({ scope }) {
  const client = useQueryClient()
  const [draft, setDraft] = useState(null)
  const [saved, setSaved] = useState(false)
  const controller = useRef(null)
  useEffect(() => () => controller.current?.abort(), [])
  const query = useQuery({
    queryKey: analysisSettingsKey(scope),
    queryFn: ({ signal }) => api.getAnalysisSettings(scope.storeId, { signal }),
    enabled: Boolean(scope.memberId && scope.storeId), retry: false,
  })
  const value = draft ?? query.data
  const mutation = useMutation({
    mutationFn: (settings) => {
      controller.current = new AbortController()
      return api.saveAnalysisSettings(scope.storeId, settings, { signal: controller.current.signal })
    },
    onSuccess: (settings) => {
      if (!sameScope(scope) || controller.current?.signal.aborted) return
      client.setQueryData(analysisSettingsKey(scope), settings)
      client.invalidateQueries({ queryKey: weeklyAnalysisKey(scope) })
      client.invalidateQueries({ queryKey: ['sales', 'analysis', scope.memberId, scope.sessionEpoch, scope.storeId] })
      setDraft(null)
      setSaved(true)
    },
  })
  const change = (next) => { setDraft(next); setSaved(false); mutation.reset() }
  if (!scope.memberId || !scope.storeId) return <Card><p className="text-caption text-ink-sub">매장을 선택하면 주간 분석 수신 설정을 바꿀 수 있어요.</p></Card>
  return <section aria-labelledby="weekly-settings-title" className="flex flex-col gap-3">
    <h2 id="weekly-settings-title" className="text-label font-bold text-ink">주간 AI 매출 분석</h2>
    {query.isPending ? <p className="text-caption text-ink-sub">설정을 조회하고 있어요.</p> : query.isError ? <Card><InlineError>{query.error.message}</InlineError><button type="button" onClick={() => query.refetch()} className="min-h-11 font-bold text-woori-blue">다시 조회</button></Card> : <Card tone="line" pad="p-4" gap="gap-3">
      <p className="text-caption text-ink-sub">매주 월요일 오전 9시부터 지난주 매출을 분석해요.</p>
      <fieldset disabled={mutation.isPending} className="flex flex-col gap-3">
        <legend className="sr-only">수신 모드와 분류</legend>
        <div role="group" aria-label="분석 수신 모드" className="segmented-control flex">{[['BALANCED', '골고루'], ['SALES_FOCUSED', '매출 위주']].map(([mode, label]) => <button key={mode} type="button" aria-pressed={value?.mode === mode} onClick={() => change({ ...value, mode })} className={`min-h-8 flex-1 rounded-lg text-caption font-bold ${value?.mode === mode ? 'bg-white text-woori-blue shadow-sm' : 'text-ink-sub'}`}>{label}</button>)}</div>
        <p className="text-caption text-ink-sub">매출 위주로 선택하면 매출 추이를 먼저 보여드려요.</p>
        <div>{ANALYSIS_CATEGORIES.map(([category, label]) => <Toggle key={category} label={label} checked={!value?.disabledCategories.includes(category)} disabled={mutation.isPending} onChange={(on) => change({ ...value, disabledCategories: on ? value.disabledCategories.filter((item) => item !== category) : [...value.disabledCategories, category] })} />)}</div>
      </fieldset>
      {mutation.isError && <InlineError>{mutation.error.message}</InlineError>}
      {saved && <p role="status" className="text-caption text-woori-blue">수신 설정을 저장했어요.</p>}
      <button type="button" disabled={mutation.isPending || !draft} onClick={() => mutation.mutate(value)} className="min-h-11 rounded-xl bg-woori-blue px-4 text-label font-bold text-white disabled:opacity-40">{mutation.isPending ? '저장 중…' : '저장'}</button>
    </Card>}
  </section>
}
