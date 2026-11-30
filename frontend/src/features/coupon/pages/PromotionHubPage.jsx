import { Link } from 'react-router-dom'
import { ChevronRight, SlidersHorizontal } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Pill } from '@/components/common/ui'
import { usePromotion } from '@/features/coupon/queries'

/**
 * 14-0 프로모션 (UF-07) — 상단 '프로모션' 아이콘으로 연다
 *   에이전트가 추천한 프로모션을 먼저 보여 주고(→ 14 추천 상세에서 검토 · 결정),
 *   추천 기준(목표 · 예산 · 제외 메뉴 · 시간대)을 바꾸는 운영 설정은 그다음 화면으로 둔다
 * TODO API 가 생기면 추천 목록(승인 대기)을 서버에서 받는다. 지금은 목업 추천 1건
 */
export default function PromotionHubPage() {
  const { data: p } = usePromotion()
  const recommendations = [p]

  return (
    <Screen title="프로모션">
      <Eyebrow>AI 추천 · 승인 대기 {recommendations.length}건</Eyebrow>
      <H1>{'에이전트가 추천한\n프로모션이에요'}</H1>

      {recommendations.map((rec) => (
        <Card key={rec.id} className="relative">
          <div className="flex items-start gap-2">
            <h2 className="text-h2 font-bold text-ink">
              {/* 카드 전체를 누르면 추천 상세로 (안쪽 버튼은 relative z-10 으로 따로 눌린다) */}
              <Link
                to={`/promotions/${rec.id}`}
                className="after:absolute after:inset-0 after:rounded-card focus-visible:outline-none focus-visible:after:ring-2 focus-visible:after:ring-woori-blue"
              >
                {rec.title.replace('\n', ' ')}
              </Link>
            </h2>
            <span className="ml-auto shrink-0">
              <Pill tone="amber">승인 대기</Pill>
            </span>
          </div>
          <KV label="혜택" value={rec.benefit} />
          <KV label="적용 메뉴" value={rec.menu} />
          <KV label="기간" value={rec.period} />
          <KV label="이용 시간" value={rec.time} />
          <KV label="최대 할인 부담" value={rec.maxDiscount} />
          <KV label="예상 마진율" value={rec.margin} tone="deep" />
          <span className="flex items-center gap-0.5 self-end text-label font-bold text-woori-deep">
            자세히 보고 결정 <ChevronRight size={16} aria-hidden="true" />
          </span>
        </Card>
      ))}

      <Card tone="line">
        <div className="flex items-center gap-2">
          <SlidersHorizontal size={18} aria-hidden="true" className="text-ink-sub" />
          <H2>추천 기준</H2>
        </div>
        <P tone="mute" small>
          목표 · 월 예산 · 제외 메뉴 · 제외 시간대를 바꾸면 다음 추천부터 반영돼요.
        </P>
        <Button variant="outline" to="/settings/promotion">
          프로모션 운영 설정
        </Button>
      </Card>

      <Button variant="text" to="/sales/promotions">
        진행 중 · 지난 프로모션 성과 보기 ›
      </Button>
    </Screen>
  )
}
