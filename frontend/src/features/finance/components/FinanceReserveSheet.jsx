import { useState } from 'react'
import { ExternalLink } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { formatCashflowAmount } from '@/utils/format'
import { FINANCE_ACTION, FINANCE_INPUT, FINANCE_PRIMARY, fundsNumber, parkingNotice, monthSalesIncomplete } from '../fundsPlanModel'

export default function FinanceReserveSheet({ open, onClose, data, input, onApply }) {
  return <Sheet open={open} onOpenChange={(next) => { if (!next) onClose() }} title="세금 예비 자금·잠깐 보관" description="월세와 부가세를 낼 돈을 미리 나눠 두세요.">
    {open && <ReserveContent data={data} input={input} onApply={onApply} />}
  </Sheet>
}

function ReserveContent({ data, input, onApply }) {
  const [percentage, setPercentage] = useState(input.reservePercentage ?? '')
  const [error, setError] = useState(null)
  const submit = (event) => {
    event.preventDefault()
    try {
      const value = fundsNumber(percentage)
      if (value > 100) throw new Error('따로 둘 비율은 0~100%로 입력해 주세요.')
      onApply({ ...input, reservePercentage: value })
    } catch (cause) { setError(cause.message) }
  }
  return <div className="flex flex-col gap-5 pb-5">
    <div className="rounded-card bg-surface-muted p-4"><p className="text-caption text-ink-sub">이번 달 받은 매출</p><p className="num mt-2 text-h2 font-bold text-ink">{formatCashflowAmount(data?.monthSales)}</p><p className="mt-1 text-caption text-ink-sub">매출 자료를 받은 {data?.receivedSalesDays ?? 0}일 기준이에요.</p></div>
    <form onSubmit={submit} className="flex flex-col gap-3">
      <label className="flex flex-col gap-2 text-label font-bold text-ink">매출에서 따로 둘 비율 (%)<input required type="number" min="0" max="100" step="0.01" className={FINANCE_INPUT} value={percentage} onChange={(e) => setPercentage(e.target.value)} placeholder="사장님이 정한 비율" /></label>
      <p className="text-caption leading-relaxed text-ink-sub">매출 × 입력한 비율로 예비 자금 목표를 계산해요. 실제 부가세 납부액은 사업자 과세 유형과 매입 공제 등에 따라 달라요.</p>
      {error && <InlineError>{error}</InlineError>}
      <button type="submit" className={FINANCE_PRIMARY}>예비 자금 목표 적용하기</button>
    </form>
    <div className="grid grid-cols-2 gap-3 rounded-card bg-woori-tint p-4"><div><p className="text-caption text-ink-sub">세금 예비 자금 목표</p><p className="num mt-1 text-label font-bold text-woori-deep">{monthSalesIncomplete(data) ? '매출 자료 확인 필요' : data?.reserveAmount == null ? '비율을 정해 주세요' : formatCashflowAmount(data.reserveAmount)}</p></div><div><p className="text-caption text-ink-sub">운영·예비 자금을 뺀 금액</p><p className="num mt-1 text-label font-bold text-ink">{data?.parkingAmount == null || monthSalesIncomplete(data) ? parkingNotice(data) : formatCashflowAmount(data.parkingAmount)}</p></div></div>
    <section className="flex flex-col gap-3 border-t border-line pt-4"><h3 className="text-h2 font-bold text-ink">다음 지출 전까지 잠깐 맡겨두기</h3><p className="text-caption text-ink-sub">필요할 때 꺼낼 수 있는지, 사업자 계좌로 이용할 수 있는지 확인한 뒤 보관 방법을 골라보세요.</p>
      <a className={`${FINANCE_ACTION} justify-between bg-surface-muted`} href="https://www.kakaobank.com/products/safeboxes" target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer">파킹통장 보관 방법·이용 조건<ExternalLink size={16} /><span className="sr-only">카카오뱅크 공식 사이트, 새 창</span></a>
      <a className={`${FINANCE_ACTION} justify-between bg-surface-muted`} href="https://kakaobank.com/products/sohoVatBox" target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer">사업자 세금 예비 자금 보관 방법<ExternalLink size={16} /><span className="sr-only">카카오뱅크 공식 사이트, 새 창</span></a>
      <p className="text-caption text-ink-sub">이 화면에서 돈이 이체되지는 않아요. 보관·가입은 은행에서 직접 진행해 주세요.</p>
    </section>
  </div>
}
