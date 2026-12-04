import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useCouponReadScope } from './queries'
import { cancelCouponPreview, couponPreviewKey, updateCouponPreview } from './couponComposerModel'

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
  const change = (id, transform) => {
    if (!scope.memberId || !scope.storeId) throw new Error('로그인하고 매장을 선택해 주세요.')
    let changed
    client.setQueryData(key, (previous = []) => {
      if (!previous.some((item) => item.id === id)) throw new Error('수정할 시연 쿠폰을 찾지 못했어요.')
      return previous.map((item) => {
        if (item.id !== id) return item
        changed = transform(item)
        return changed
      })
    })
    return changed
  }
  return { records: data, save, update: (id, changes) => change(id, (record) => updateCouponPreview(record, changes)), cancel: (id) => change(id, cancelCouponPreview) }
}
