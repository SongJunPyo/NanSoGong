import { Screen } from '@/components/common/layout'
import { Card, ListRow, P } from '@/components/common/ui'
import { useMyMember, useMyStores, useLogout } from '@/hooks/useAuthSession'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import AuthButton from '@/components/auth/AuthButton'
import { Switch } from '@/components/ui/switch'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { useMallConnections } from '@/features/integration/mallConnectQueries'
import { connectionSummary } from '@/features/integration/mallConnectModel'
import { usePosIntegrations } from '@/features/integration/posMenuQueries'
import { posConnectionSummary } from '@/features/integration/posMenuModel'
import SettingsProfileAvatar from '@/features/store/components/SettingsProfileAvatar'
import { useLockSettings } from '@/hooks/useLockSettings'

const Group = ({ title, children }) => (
  <>
    <p className="text-[13px] font-bold text-ink-mute">{title}</p>
    <Card tone="line" gap="gap-0" pad="px-4 py-1">
      {children}
    </Card>
  </>
)

/** 51 설정 */
export default function SettingsPage() {
  const member = useMyMember()
  const memberId = useAuthStore((state) => state.user?.memberId)
  const stores = useMyStores()
  const storeId = useStoreSelection(state => state.storeId)
  const store = stores.data?.find(item => item.storeId === storeId)
  const logout = useLogout()
  const malls = useMallConnections()
  const posIntegrations = usePosIntegrations()
  const lock = useLockSettings()
  const isAssistantEnabled = useAiAssistantStore((state) => state.isAssistantEnabled)
  const setAssistantEnabled = useAiAssistantStore((state) => state.setAssistantEnabled)
  return (
    <Screen title="설정">
      <Card>
        <div className="flex items-center gap-3">
          <SettingsProfileAvatar key={memberId ?? 'guest'} memberId={memberId} />
          <div>
            <p className="text-base font-bold text-ink">{member.data?.name ? `${member.data.name} 사장님` : '회원정보 조회 중'}</p>
            <P small>{store?.name ?? store?.bizName ?? '선택한 매장이 없어요.'}</P>
          </div>
        </div>
      </Card>
      <Group title="계정">
        <ListRow title="회원 정보" to="/settings/member" />
        <ListRow title="매장 정보" value={store?.address ?? ''} to="/settings/store" />
      </Group>
      <Group title="연동">
        <ListRow title="POS 서비스 연동" value={posConnectionSummary(posIntegrations.data)} to="/settings/integrations" />
        <ListRow title="외부 쇼핑몰 연동" value={connectionSummary(malls.data)} to="/settings/integrations/malls" />
      </Group>
      <Group title="운영">
        <ListRow title="알림 설정" to="/settings/notifications" />
        <ListRow title="운영 일정 관리" to="/schedule/new" />
      </Group>
      <Group title="환경설정">
        <div className="[&_.text-ink]:text-ink-sub">
          <Switch label="AI 기능 도우미" checked={isAssistantEnabled} onCheckedChange={setAssistantEnabled} />
        </div>
      </Group>
      <Group title="보안">
        <ListRow title="민감 정보 잠금" value={lock.data ? (lock.data.enabled ? '켜짐' : '꺼짐') : ''} to="/settings/lock" />
      </Group>
      <AuthButton variant="outline" busy={logout.pending} onClick={logout.submit}>
        로그아웃
      </AuthButton>
    </Screen>
  )
}
