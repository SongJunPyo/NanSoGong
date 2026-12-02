import { Spinner } from '@/components/ui/loading'

/** 조회 조건이 바뀌거나 재시도할 때 결과 영역에 동일한 진행 표시를 제공한다. */
export default function SalesLoading({ label, compact = false }) {
  return <div aria-busy="true" className={`flex items-center justify-center rounded-input border border-woori-blue/15 bg-woori-tint ${compact ? 'px-3 py-3' : 'min-h-40 p-6'}`}>
    <Spinner showLabel label={label} size={compact ? 18 : 24} />
  </div>
}
