import { Link, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, P } from '@/components/common/ui'
import { useCouponReadScope } from '@/features/coupon/queries'
import BenefitsTabs from '../components/BenefitsTabs'
import CouponRecommendationResult from '../components/CouponRecommendationResult'

/** 14 쿠폰 추천 (UF-07 3) — 주소의 id 는 추천(제안) 번호 */
export default function PromotionDetailPage() {
  const { id } = useParams()
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="쿠폰" tab wide>
      <BenefitsTabs />
      {!memberId || !storeId ? <Card><P>로그인하고 매장을 선택하면 추천을 볼 수 있어요.</P><Link to="/" className="font-bold text-woori-deep underline">홈으로</Link></Card>
        : <CouponRecommendationResult key={`${memberId}:${sessionEpoch}:${storeId}:${id}`} id={id} />}
    </Screen>
  )
}
