import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { useMenus, useNewMenuSuggestion, useMenuCategories } from '@/features/menu/queries'
import MenuForm from '@/features/menu/components/MenuForm'
import { AddForm } from '@/features/menu/components/MenuSuggestionDetail'
import MenuTabs from '@/features/menu/components/MenuTabs'

/** 메뉴 상세 주소 (/menu/:id/edit, /menu/new/edit). 목록의 팝업과 같은 입력 폼을 쓴다 */
export default function MenuEditPage() {
  const { id } = useParams()
  const navigate = useNavigate()
  const query = useMenus()
  const [params] = useSearchParams()
  const suggestionId = params.get('suggestionId')
  const creating = id === 'new'
  const menu = creating ? null : query.data?.find((entry) => String(entry.id) === id)
  return (
    <Screen title={creating ? '메뉴 추가' : '메뉴 수정'} tab>
      <MenuTabs />
      {!creating && query.isPending ? <SkeletonCard />
        : !creating && query.error ? <Card tone="warn"><p role="alert">{query.error.message}</p></Card>
          : !creating && (!menu || menu.deletedAt) ? <Card tone="line"><p role="status" className="text-label text-ink-sub">메뉴를 찾을 수 없어요. 삭제된 메뉴는 메뉴 기록에서 복구해 주세요.</p><button type="button" onClick={() => navigate('/menu')} className="text-label font-bold text-woori-deep">메뉴 관리로 이동</button></Card>
            : creating && suggestionId ? <SuggestedCreate suggestionId={suggestionId} /> : <Card tone="line"><MenuForm key={id} initial={menu} onSaved={() => navigate('/menu')} onCancel={() => navigate('/menu')} /></Card>}
    </Screen>
  )
}

function SuggestedCreate({ suggestionId }) {
  const detail = useNewMenuSuggestion(suggestionId)
  const categories = useMenuCategories()
  if (detail.error || categories.error) return <p role="alert">{(detail.error ?? categories.error).message}</p>
  if (!detail.data || !categories.data) return <SkeletonCard />
  return <Card tone="line"><AddForm key={suggestionId} detail={detail.data} categories={categories.data} /></Card>
}
