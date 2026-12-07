import { useState } from 'react'
import { Link } from 'react-router-dom'
import { RefreshCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useMenus } from '@/features/menu/queries'
import { usePosIntegrations, usePosMenuActions, usePosMenuMappings } from '@/features/integration/posMenuQueries'
import { mappingChoices, pageAfterShrink } from '@/features/integration/posMenuModel'

const STATUS = {
  UNMAPPED: { label: '미연결', tone: 'amber' },
  MAPPED: { label: '연결됨', tone: 'ok' },
  EXCLUDED: { label: '제외', tone: 'gray' },
}
const FILTERS = [['UNMAPPED', '미연결', 'unmapped'], ['MAPPED', '연결됨', 'mapped'], ['EXCLUDED', '제외', 'excluded'], [null, '전체', null]]
const BUTTON = 'min-h-11 rounded-lg border border-line bg-white px-3 text-caption font-bold text-ink hover:bg-surface-muted disabled:opacity-50'

/** 연결 행 하나: 후보 고르기 · 직접 고르기 · 제외 · 연결 풀기. 규칙 위반은 서버 문구를 그대로 보여 준다 */
function MappingRow({ row, integrationId, menus, disabled, onReset }) {
  const action = usePosMenuActions()
  const [picking, setPicking] = useState(false)
  const [error, setError] = useState('')
  const isOption = row.posOptionCode !== ''
  // 기본 메뉴 행은 앱 기본 메뉴에, 옵션 행은 앱 옵션에만 연결한다 (옵션은 그 POS 메뉴가 연결된 앱 메뉴의 옵션이어야 한다: 서버가 확인)
  const picker = mappingChoices(row, menus)
  const busy = action.isPending || disabled
  const change = async (status, menuId = null) => {
    setError('')
    try {
      const result = await action.mutateAsync((api, storeId) => api.updatePosMenuMapping(storeId, integrationId, row.mappingId, { status, menuId }))
      setPicking(false)
      toast(status === 'MAPPED' ? '연결했어요. 재고 차감에는 최대 1시간 안에 반영돼요.' : status === 'EXCLUDED' ? '재고를 쓰지 않는 메뉴로 제외했어요.' : '연결을 풀었어요.')
      if (result.resetOptionMappingIds?.length) onReset(result.resetOptionMappingIds.length)
    } catch (err) { setError(err.message) }
  }
  const state = STATUS[row.status]
  return (
    <li className={`flex flex-col gap-2 py-4 ${isOption ? 'pl-4' : ''}`}>
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-label font-bold text-ink">{isOption && <span className="mr-1 text-ink-sub">↳ 옵션</span>}{row.posName}</p>
          <p className="mt-0.5 text-caption text-ink-sub">POS 코드 {row.posMenuCode}{isOption ? ' / ' + row.posOptionCode : ''}{isOption && row.posMenuName ? ' · ' + row.posMenuName + '의 옵션' : ''}</p>
        </div>
        <Pill tone={state.tone}>{state.label}</Pill>
      </div>
      {row.status === 'MAPPED' && <p className="text-caption text-ink">→ 앱 {isOption ? '옵션' : '메뉴'} <strong>{row.menuName}</strong>
        {row.recipeReady === false && <span className="ml-1 font-bold text-warning">· 레시피 없음 (판매해도 재고가 차감되지 않아요. <Link to="/menu" className="underline">메뉴 관리에서 등록</Link>)</span>}</p>}
      {row.status === 'UNMAPPED' && row.candidates.length > 0 && !picking && <div className="flex flex-wrap items-center gap-2">
        <span className="text-caption text-ink-sub">비슷한 이름:</span>
        {row.candidates.map((candidate) => <button key={candidate.menuId} type="button" disabled={busy} onClick={() => change('MAPPED', candidate.menuId)} className={BUTTON}>{candidate.name} <span className="font-normal text-ink-sub">{Math.round(Number(candidate.score) * 100)}%</span></button>)}
      </div>}
      {picking && (picker.state === 'error'
        ? <div role="alert" className="flex flex-wrap items-center gap-2 text-caption text-danger">앱 메뉴를 불러오지 못했어요: {picker.message}<button type="button" onClick={() => menus.refetch()} className={BUTTON}>다시 불러오기</button></div>
        : picker.state === 'loading' ? <p role="status" className="text-caption text-ink-sub">앱 메뉴를 불러오고 있어요…</p>
          : <label className="flex flex-col gap-1 text-caption text-ink-sub">{isOption ? '연결할 앱 옵션' : '연결할 앱 메뉴'}
            <select defaultValue="" disabled={busy} onChange={(event) => { if (event.target.value) change('MAPPED', Number(event.target.value)) }} className="h-11 rounded-input border border-line bg-white px-3 text-label text-ink">
              <option value="">{picker.state === 'ready' ? '고르세요' : isOption ? '앱 메뉴에 옵션이 없어요' : '앱 메뉴가 없어요'}</option>
              {picker.choices.map((choice) => <option key={choice.id} value={choice.id}>{choice.label}</option>)}
            </select>
          </label>)}
      <div className="flex flex-wrap gap-2">
        <button type="button" disabled={busy} onClick={() => setPicking(!picking)} className={BUTTON}>{picking ? '닫기' : row.status === 'MAPPED' ? '연결 바꾸기' : '직접 고르기'}</button>
        {row.status !== 'EXCLUDED' && <button type="button" disabled={busy} onClick={() => change('EXCLUDED')} className={BUTTON}>재고 안 씀 (제외)</button>}
        {row.status !== 'UNMAPPED' && <button type="button" disabled={busy} onClick={() => change('UNMAPPED')} className={BUTTON}>연결 풀기</button>}
      </div>
      {error && <p role="alert" className="text-caption text-danger">{error}</p>}
    </li>
  )
}

/** 회원 · 세션 · 매장이 바뀌면 화면 상태를 처음부터 */
export default function PosMenuMappingPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <PosMenuMappingContent key={`${memberId}:${epoch}:${storeId}`} />
}

/**
 * POS 메뉴 연결 (UF-04 5 · 6단계, #155): POS 판매 메뉴 · 옵션을 앱 메뉴 · 옵션에 연결한다.
 * 연결해야 메뉴 분석이 그 메뉴로 세고 판매가 레시피대로 재고에서 차감된다. 앱 메뉴를 POS 에 만들지는 않는다 (#135 B안).
 */
function PosMenuMappingContent() {
  const integrations = usePosIntegrations()
  const [chosen, setChosen] = useState(null)
  const [status, setStatus] = useState('UNMAPPED')
  const [page, setPage] = useState(0)
  const [resetCount, setResetCount] = useState(0)
  const [syncError, setSyncError] = useState('')
  const [syncing, setSyncing] = useState(false)
  const list = integrations.data ?? []
  const integration = list.find((entry) => entry.integrationId === chosen) ?? list[0]
  const mappings = usePosMenuMappings(integration?.integrationId, status, page)
  const menus = useMenus()
  const action = usePosMenuActions()
  const sync = async () => {
    if (syncing) return
    setSyncError(''); setSyncing(true)
    try {
      const result = await action.mutateAsync((api, storeId) => api.syncPosMenus(storeId, integration.integrationId))
      toast(`POS 메뉴 ${result.total}개를 불러왔어요. 새로 생긴 것 ${result.added}개, 이름이 바뀐 것 ${result.renamed}개.`)
    } catch (err) { setSyncError(err.message) }
    finally { setSyncing(false) }
  }
  const filter = (value) => { setStatus(value); setPage(0) }
  const counts = mappings.data?.counts
  const pageData = mappings.data?.mappings
  // 처리해서 목록이 줄어 지금 페이지가 없어지면 남은 마지막 페이지로 옮긴다 (렌더 중에 맞춘다)
  const shrunk = pageData && !mappings.isPlaceholderData ? pageAfterShrink(page, pageData.totalPages) : null
  if (shrunk !== null && shrunk !== page) setPage(shrunk)

  return (
    <Screen title="POS 메뉴 연결">
      <div><h2 className="text-h2 font-bold text-ink">POS 메뉴 연결</h2><p className="mt-1 text-label text-ink-sub">POS에서 파는 메뉴 · 옵션을 앱 메뉴와 연결해요. 연결해야 메뉴 분석과 재고 차감에 쓰여요.</p></div>
      {integrations.isPending ? <SkeletonCard lines={3} />
        : integrations.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{integrations.error.message}</p></Card>
          : !integration ? <Card tone="line"><p className="text-label text-ink">연결된 POS가 없어요.</p><Link to="/settings/integrations" className="text-label font-bold text-woori-deep underline">연동 관리로 이동</Link></Card>
            : <>
              <Card tone="line" gap="gap-3" pad="p-4">
                {list.length > 1 && <label className="flex flex-col gap-1 text-caption text-ink-sub">POS 계정
                  <select value={integration.integrationId} onChange={(event) => { setChosen(Number(event.target.value)); setPage(0) }} className="h-11 rounded-input border border-line bg-white px-3 text-label text-ink">
                    {list.map((entry) => <option key={entry.integrationId} value={entry.integrationId}>POS 연동 {entry.integrationId}{entry.status !== 'CONNECTED' ? ' (' + entry.status + ')' : ''}</option>)}
                  </select>
                </label>}
                <p className="text-caption text-ink-sub">마지막으로 받은 시각: {integration.lastSyncedAt ? integration.lastSyncedAt.slice(0, 16).replace('T', ' ') : '아직 없음'}{integration.status === 'DISCONNECTED' ? ' · 연결을 해제한 POS라 메뉴를 불러올 수 없어요. 연결 수정은 할 수 있어요.' : ''}</p>
                <ButtonLoading variant="secondary" loading={syncing} loadingText="불러오는 중..." disabled={integration.status === 'DISCONNECTED'} onClick={sync}><RefreshCw size={15} aria-hidden="true" />POS 메뉴 불러오기</ButtonLoading>
                {syncError && <p role="alert" className="text-caption text-danger">{syncError}</p>}
              </Card>
              {resetCount > 0 && <Card tone="amber" gap="gap-2" pad="p-4"><p className="text-label text-ink">기본 메뉴 연결이 바뀌어 옵션 {resetCount}개 연결이 풀렸어요. 그 옵션이 들어간 판매는 다시 연결해야 차감돼요.</p><button type="button" onClick={() => { filter('UNMAPPED'); setResetCount(0) }} className={BUTTON + ' self-start'}>미연결 옵션 보기</button></Card>}
              <div role="group" aria-label="연결 상태" className="segmented-control grid grid-cols-4 gap-1 rounded-input bg-surface-muted p-1">
                {FILTERS.map(([value, label, key]) => <button key={label} type="button" aria-pressed={status === value} onClick={() => filter(value)} className={`min-h-11 rounded-lg text-label ${status === value ? 'bg-white font-bold text-woori-deep shadow-sm' : 'text-ink-sub'}`}>{label}{counts && key ? ' ' + counts[key] : ''}</button>)}
              </div>
              {mappings.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{mappings.error.message}</p></Card>
                : !pageData || (shrunk !== null && shrunk !== page) ? <SkeletonCard lines={5} />
                  : <Card tone="line" gap="gap-0" pad="px-4">
                    {pageData.content.length === 0 ? <p role="status" className="py-8 text-center text-label text-ink-sub">{status === 'UNMAPPED' ? '연결할 POS 메뉴가 없어요. 새 메뉴가 생겼다면 POS 메뉴 불러오기를 눌러 주세요.' : '해당하는 POS 메뉴가 없어요.'}</p>
                      : <ul className="divide-y divide-line">{pageData.content.map((row) => <MappingRow key={row.mappingId} row={row} integrationId={integration.integrationId} menus={menus} disabled={mappings.isPlaceholderData} onReset={setResetCount} />)}</ul>}
                    {pageData.totalPages > 1 && <div className="flex items-center justify-between border-t border-line py-3 text-caption text-ink-sub">
                      <button type="button" disabled={page === 0} onClick={() => setPage(page - 1)} className={BUTTON}>이전</button>
                      <span>{page + 1} / {pageData.totalPages}</span>
                      <button type="button" disabled={page + 1 >= pageData.totalPages} onClick={() => setPage(page + 1)} className={BUTTON}>다음</button>
                    </div>}
                  </Card>}
              <ul className="flex flex-col gap-1 text-caption text-ink-sub">
                <li>· 옵션은 그 POS 메뉴가 연결된 앱 메뉴의 옵션에만 연결할 수 있어요. 기본 메뉴를 먼저 연결해 주세요.</li>
                <li>· '제외'는 재고를 쓰지 않는 메뉴예요 (예: 쇼핑백). 판매는 매출에 들어가지만 재고는 차감하지 않아요.</li>
                <li>· 연결을 바꾸면 그전에 차감하지 못한 판매는 최대 1시간 안에 다시 차감돼요. 이미 차감한 판매는 다시 계산하지 않아요.</li>
                <li>· 앱에 만든 메뉴를 POS에 자동으로 등록하지는 않아요. POS에 메뉴를 등록한 뒤 불러와서 연결해 주세요.</li>
              </ul>
            </>}
    </Screen>
  )
}
