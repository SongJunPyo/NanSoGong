import { useRef, useState } from 'react'
import { Sheet } from '@/components/ui/sheet'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import { Card, Pill } from '@/components/common/ui'
import { cashflowConnectionNotice } from '@/utils/cashflow'
import { useFinanceAccountAction, useFinanceAccounts } from '../queries'

const STATUS_LABELS = { CONNECTED: '등록 계좌', CLOSED: '해지 계좌', ERROR: '정보 확인 필요' }
const buttonClass = 'min-h-11 rounded-input border border-line px-3 text-caption font-bold text-woori-deep disabled:opacity-40'

export default function FinanceAccountsSheet({ open, onClose }) {
  return <Sheet open={open} onOpenChange={(next) => { if (!next) onClose() }} title="정산 계좌 관리" description="자금 캘린더에 반영할 계좌를 선택해 주세요.">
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
      if (action.isCurrent()) setNotice({ accountId: account.accountId, message: account.included ? '캘린더에서 숨겼어요. 기존 내역은 유지돼요.' : '캘린더에 표시하도록 설정했어요.', error: false })
    } catch (error) {
      if (action.isCurrent()) setNotice({ accountId: account.accountId, message: `${error.message} 저장 여부는 다시 조회해 확인해 주세요.`, error: true })
    } finally { lock.current = false }
  }
  return <div className="flex flex-col gap-4 pb-5">
    <p className="rounded-input bg-woori-tint p-3 text-caption text-ink-sub">켜면 이 계좌의 입출금을 캘린더에 보여드려요. 끄면 캘린더와 새 비용 연결 목록에서 숨겨지며, 기존 거래와 등록한 비용은 유지돼요.</p>
    <button type="button" className={`${buttonClass} self-start`} disabled={query.isFetching || action.isPending} onClick={() => query.refetch()}>{query.isFetching ? '조회 중…' : '계좌 다시 조회'}</button>
    {query.isPending && <Spinner showLabel label="저장된 계좌를 조회 중이에요" />}
    {query.isError && <div><InlineError>{query.error.message}</InlineError>{accounts && <p className="mt-1 text-caption text-ink-sub">이전에 조회한 계좌예요. 다시 조회한 뒤 설정을 바꿔 주세요.</p>}</div>}
    {connectionNotice && <p role="status" className="rounded-input bg-warning-bg p-3 text-caption text-warning">{connectionNotice}</p>}
    {accounts && <>
      {!accounts.content.length && <p className="py-5 text-label text-ink-sub">등록된 계좌가 없어요. 입출금 내역을 받을 계좌가 필요해요.</p>}
      <ul className="flex flex-col gap-3">
        {accounts.content.map((account) => <li key={account.accountId}>
          <Card tone="line" gap="gap-2" pad="p-4">
            <div className="flex flex-wrap items-start justify-between gap-2"><div className="min-w-0"><h3 className="break-words text-label font-bold text-ink">{account.alias || '저장된 계좌'}</h3><p className="mt-1 break-words text-caption text-ink-sub">{account.institutionName} · {account.accountMask}</p></div><Pill tone="gray">{STATUS_LABELS[account.status] ?? '상태 확인 필요'}</Pill></div>
            <div className="mt-1 flex items-center justify-between gap-3">
              <div><p className="text-caption font-bold text-ink">캘린더에 표시</p><p className="mt-0.5 text-[11px] text-ink-sub">{account.included ? '입출금을 표시하고 있어요' : '입출금이 숨겨져 있어요'}</p></div>
              <button type="button" role="switch" aria-label={`${account.alias || '저장된 계좌'} 캘린더에 표시`} aria-checked={account.included} aria-busy={action.isPending && action.variables?.accountId === account.accountId} disabled={action.isPending || query.isFetching || query.isError} onClick={() => save(account)} className="inline-flex min-h-11 shrink-0 cursor-pointer items-center gap-2 rounded-lg px-1 text-caption font-bold text-ink-sub focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40">
                <span aria-hidden="true">{action.isPending && action.variables?.accountId === account.accountId ? '저장 중…' : account.included ? 'ON' : 'OFF'}</span>
                <span aria-hidden="true" className={`relative inline-flex h-6 w-11 items-center rounded-full transition-colors ${account.included ? 'bg-woori-deep' : 'bg-ink-mute'}`}><span className={`inline-block size-5 rounded-full bg-white shadow-sm transition-transform ${account.included ? 'translate-x-[22px]' : 'translate-x-0.5'}`} /></span>
              </button>
            </div>
            {notice?.accountId === account.accountId && <p role={notice.error ? 'alert' : 'status'} className={`text-caption ${notice.error ? 'text-danger' : 'text-woori-deep'}`}>{notice.message}</p>}
          </Card>
        </li>)}
      </ul>
      {totalPages > 1 && <nav aria-label="계좌 목록 페이지" className="flex items-center justify-between gap-2"><button type="button" className={buttonClass} disabled={page === 0 || query.isFetching || action.isPending} onClick={() => { setNotice(null); setPage((value) => value - 1) }}>이전</button><span className="text-caption text-ink-sub">{page + 1} / {totalPages}</span><button type="button" className={buttonClass} disabled={page + 1 >= totalPages || query.isFetching || action.isPending} onClick={() => { setNotice(null); setPage((value) => value + 1) }}>다음</button></nav>}
    </>}
  </div>
}
