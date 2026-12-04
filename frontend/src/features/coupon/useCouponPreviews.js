import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useCouponReadScope } from './queries'
import { couponPreviewKey } from './couponComposerModel'

/** 화면 시연 기록만 로그인 세션·매장별 메모리에 둔다. 실제 쿠폰 조회 캐시에 섞지 않는다. */
export function useCouponPreviews() {
  const scope = useCouponReadScope()
  const client = useQueryClient()
  const key = couponPreviewKey(scope)
  const { data = [] } = useQuery({ queryKey: key, queryFn: async () => [], initialData: [], enabled: false, gcTime: Infinity })
  const save = (record) => {
    if (!scope.memberId || !scope.storeId) throw new Error('로그인하고 매장을 선택해 주세요.')
    client.setQueryData(key, (previous = []) => [record, ...previous.filter((item) => item.id !== record.id)].slice(0, 100))
  }
  return { records: data, save }
}
