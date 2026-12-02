import { useRef, useState } from 'react'
import { Sheet } from '@/components/ui/sheet'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import { Card, Pill } from '@/components/common/ui'
import { cashflowConnectionNotice } from '@/utils/cashflow'
import { useFinanceAccountAction, useFinanceAccounts } from '../queries'

const STATUS_LABELS = { CONNECTED: '연결 기록', CLOSED: '해지 · 과거 기록 보존', ERROR: '계좌 상태 확인 필요' }
const buttonClass = 'min-h-11 rounded-input border border-line px-3 text-caption font-bold text-woori-deep disabled:opacity-40'

export default function FinanceAccountsSheet({ open, onClose }) {
  return <Sheet open={open} onOpenChange={(next) => { if (!next) onClose() }} title="정산 계좌 관리" description="저장된 계좌의 집계 포함 여부를 설정해요. 새 은행 연결이나 인증은 진행하지 않아요.">
    {open && <AccountContent />}
  </Sheet>
}

function AccountContent() {
  const [page, setPage] = useState(0)
  const [notice, setNotice] = useState(null)
  const query = useFinanceAccounts(page, true)
  const action = useFinanceAccountAction()
  const lock = useRef(false)
  const accounts = query.data?.accounts
  const pagination = accounts?.page ?? accounts
  const totalPages = pagination?.totalPages ?? 0
  if (accounts && !query.isFetching && page > 0 && page >= totalPages) setPage(Math.max(0, totalPages - 1))
  const connectionNotice = query.data ? cashflowConnectionNotice(query.data.connections) : ''
  const save = async (account) => {
    if (lock.current || action.isPending || query.isFetching || query.isError) return
    lock.current = true
    setNotice(null)
    try {
      await action.mutateAsync({ accountId: account.accountId, included: !account.included })
      if (action.isCurrent()) setNotice({ accountId: account.accountId, message: account.included ? '집계에서 제외했어요. 기존 거래와 비용은 보존돼요.' : '집계에 포함했어요.', error: false })
    } catch (error) {
      if (action.isCurrent()) setNotice({ accountId: account.accountId, message: `${error.message} 저장 여부는 다시 조회해 확인해 주세요.`, error: true })
    } finally { lock.current = false }
  }
  return <div className="flex flex-col gap-4 pb-5">
    <p className="text-caption text-ink-sub">서버에 저장된 계좌 기록이에요. 실제 은행 수집 검증 전이며 잔액은 표시하지 않아요.</p>
    <p className="rounded-input bg-woori-tint p-3 text-caption text-ink-sub">집계에서 빼면 자금 캘린더와 새 비용 연결 후보에서 제외돼요. 이미 등록한 비용과 원본 거래는 유지돼요.</p>
    <button type="button" className={`${buttonClass} self-start`} disabled={query.isFetching || action.isPending} onClick={() => query.refetch()}>{query.isFetching ? '조회 중…' : '계좌 다시 조회'}</button>
    {query.isPending && <Spinner showLabel label="저장된 계좌를 조회 중이에요" />}
    {query.isError && <div><InlineError>{query.error.message}</InlineError>{accounts && <p className="mt-1 text-caption text-ink-sub">이전에 조회한 계좌예요. 다시 조회한 뒤 설정을 바꿔 주세요.</p>}</div>}
    {connectionNotice && <p role="status" className="rounded-input bg-warning-bg p-3 text-caption text-warning">{connectionNotice}</p>}
    {accounts && <>
      {!accounts.content.length && <p className="py-5 text-label text-ink-sub">이 매장에 저장된 계좌가 없어요. 새 계좌 연결은 준비 중이에요.</p>}
      <ul className="flex flex-col gap-3">
        {accounts.content.map((account) => <li key={account.accountId}>
          <Card tone="line" gap="gap-2" pad="p-4">
            <div className="flex flex-wrap items-start justify-between gap-2"><div className="min-w-0"><h3 className="break-words text-label font-bold text-ink">{account.alias || '저장된 계좌'}</h3><p className="mt-1 break-words text-caption text-ink-sub">{account.institutionName} · {account.accountMask}</p></div><Pill tone="gray">{STATUS_LABELS[account.status] ?? '상태 확인 필요'}</Pill></div>
            <button type="button" role="switch" aria-label={`${account.alias || '저장된 계좌'} 집계 포함`} aria-checked={account.included} disabled={action.isPending || query.isFetching || query.isError} onClick={() => save(account)} className={`${buttonClass} self-start ${account.included ? 'bg-woori-tint' : 'bg-white'}`}>{action.isPending && action.variables?.accountId === account.accountId ? '저장 중…' : account.included ? '집계 포함' : '집계 제외'}</button>
            {notice?.accountId === account.accountId && <p role={notice.error ? 'alert' : 'status'} className={`text-caption ${notice.error ? 'text-danger' : 'text-woori-deep'}`}>{notice.message}</p>}
          </Card>
        </li>)}
      </ul>
      {totalPages > 1 && <nav aria-label="계좌 목록 페이지" className="flex items-center justify-between gap-2"><button type="button" className={buttonClass} disabled={page === 0 || query.isFetching || action.isPending} onClick={() => { setNotice(null); setPage((value) => value - 1) }}>이전</button><span className="text-caption text-ink-sub">{page + 1} / {totalPages}</span><button type="button" className={buttonClass} disabled={page + 1 >= totalPages || query.isFetching || action.isPending} onClick={() => { setNotice(null); setPage((value) => value + 1) }}>다음</button></nav>}
    </>}
  </div>
}
