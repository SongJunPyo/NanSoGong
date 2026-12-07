import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { CircleCheck } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Pill } from '@/components/common/ui'

const DEMO_CHECK_MS = 2500 // 시연용: 확인 중 → 결제 완료까지

/**
 * 24-5 결제 돌아오기 (#466, #457 결정 10) — 쇼핑몰에서 결제한 뒤 돌아오는 화면. ?checkoutId=…
 *   쇼핑몰이 보낸 값을 그대로 믿지 않는다: 서버가 실행기 LIST_ORDERS 로 결제를 확인해 PAID 로 기록할 때까지 "확인 중"
 *   🚨 시연용: 결제 확인 API(#408)가 없어 잠시 뒤 "결제 완료"로 바꾼다. #408 뒤에는 발주 상태(PAID)를 주기적으로 조회한다
 */
export default function CheckoutReturnPage() {
  const [params] = useSearchParams()
  const checkoutId = params.get('checkoutId')
  const [paid, setPaid] = useState(false)

  useEffect(() => {
    const timer = setTimeout(() => setPaid(true), DEMO_CHECK_MS)
    return () => clearTimeout(timer)
  }, [])

  return (
    <Screen title="결제 확인" back={false}>
      <section role="status" aria-live="polite" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
        <Pill tone="amber">시연용 화면</Pill>
        {paid ? (
          <>
            <CircleCheck size={56} className="text-success" aria-hidden="true" />
            <p className="text-h2 font-bold text-ink">결제 완료</p>
            <p className="text-label text-ink-sub">주문이 들어갔어요. 도착하면 입고 확인에서 수량을 확인해 주세요.</p>
            <Button to="/orders">발주 현황 보기</Button>
          </>
        ) : (
          <>
            <span className="size-10 animate-spin rounded-full border-4 border-woori-tint border-t-woori-deep" aria-hidden="true" />
            <p className="text-h2 font-bold text-ink">결제를 확인하고 있어요</p>
            <p className="text-label text-ink-sub">쇼핑몰 주문 내역에서 {checkoutId ? `주문서 ${checkoutId}` : '이 주문서'}의 결제를 확인하는 중이에요.</p>
          </>
        )}
      </section>
    </Screen>
  )
}
