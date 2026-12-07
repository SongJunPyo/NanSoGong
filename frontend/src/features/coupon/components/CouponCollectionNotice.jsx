import { formatCashflowSyncedAt } from '@/utils/format'
import { couponCollectionView, formatCouponCount } from '../couponReadModel'

export default function CouponCollectionNotice({ collection }) {
  const view = couponCollectionView(collection)
  return <details className="rounded-input bg-surface-muted p-3 text-caption leading-relaxed text-ink-sub">
    <summary className="cursor-pointer font-semibold text-ink focus-visible:outline-2 focus-visible:outline-woori-blue">{view.title}</summary>
    <div className="mt-2 space-y-2">
      <p>{view.source} · {view.realPosVerified ? '실제 POS 수집 검증됨' : '실제 POS 전체 수집 검증 전'}</p>
      <p>선택 기간의 수신 기록 · 플러그인 사용 {formatCouponCount(view.pluginUses)} · 그 밖의 기록 {formatCouponCount(view.otherEvents)}<br />마지막 기록 수신 · {formatCashflowSyncedAt(view.lastReceivedAt)}</p>
      <p>사용 실적은 사용일을 기준으로 나중에 받은 취소도 반영해요. 수신 상태는 선택 기간에 발생한 기록을 보므로 건수·마지막 수신 시각이 다를 수 있어요.</p>
      <ul className="list-disc pl-4">{view.reasons.map((line) => <li key={line}>{line}</li>)}</ul>
    </div>
  </details>
}
