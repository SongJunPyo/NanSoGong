import { useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, H2, P, Pill } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { won } from '@/lib/format'
import { useMenus, useRecipe } from '@/features/menu/queries'
import { unitLabel } from '@/features/menu/menuModel'
import MenuTabs from '@/features/menu/components/MenuTabs'
import MenuCostSummary from '@/features/menu/components/MenuCostSummary'

/** 추천 메뉴 추가 결과 (UF-16 5단계): 등록한 메뉴 · 레시피 · 원가 계산 상태 · POS 연결 상태. 앱 등록과 POS 판매 시작은 다르다 */
export default function MenuAddedPage() {
  const [params] = useSearchParams()
  const menuId = Number(params.get('menuId'))
  const menus = useMenus()
  const recipe = useRecipe(menuId || null)
  const menu = menus.data?.find((entry) => entry.id === menuId)
  return (
    <Screen title="메뉴 추가 결과" tab>
      <MenuTabs />
      {!menuId ? <Card tone="line"><P>추가한 메뉴 정보가 없어요. AI 추천에서 메뉴 추가하기를 누르면 결과가 여기에 보여요.</P></Card>
        : menus.isPending ? <SkeletonCard lines={4} />
          : menus.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{menus.error.message}</p></Card>
            : !menu ? <Card tone="line"><P>메뉴를 찾을 수 없어요. 메뉴 관리에서 확인해 주세요.</P></Card>
              : <Card tone="line" gap="gap-4">
                <div className="flex flex-wrap items-center gap-2"><H2>{menu.name} 추가 완료</H2><Pill tone="gray">{menu.category ?? '분류 없음'}</Pill></div>
                <p className="num text-body font-bold text-ink">{won(Number(menu.price))}원</p>
                <div className="flex flex-wrap gap-2">{recipe.data?.items.map((row) => <span key={row.recipeItemId} className="rounded-lg bg-surface-muted px-3 py-2 text-label text-ink">{row.itemName} <strong className="num">{won(Number(row.quantity))}{unitLabel(row.unit)}</strong></span>)}</div>
                <MenuCostSummary menuId={menu.id} />
                <p className="text-caption text-ink-sub">{menu.posConnected ? 'POS 메뉴와 연결돼 있어요.' : 'POS에는 아직 연결되지 않았어요. POS에 메뉴를 등록한 뒤 POS 메뉴 연결에서 이 메뉴와 연결해야 판매 분석과 재고 차감에 쓰여요.'}</p>
                <p className="text-caption text-ink-sub">앱에 메뉴를 등록했다고 POS 판매가 시작되지는 않아요. 사이즈 · 온도 · 옵션은 메뉴 관리에서 더 정할 수 있어요.</p>
              </Card>}
      <Button to="/menu">메뉴 관리로 이동</Button>
    </Screen>
  )
}
