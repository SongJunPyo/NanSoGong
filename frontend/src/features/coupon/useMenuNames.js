import { useMemo } from 'react'
import { useMenus } from '@/features/menu/queries'

/** 쿠폰 조건의 menuIds → 메뉴 이름 (메뉴 도메인 목록을 읽기만 한다). 못 읽으면 빈 객체 → menuText 가 번호로 보여 준다 */
export function useMenuNames() {
  const { data } = useMenus()
  return useMemo(() => Object.fromEntries((data ?? []).map((menu) => [menu.id, menu.name])), [data])
}
