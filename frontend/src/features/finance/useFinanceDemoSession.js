import { useEffect, useMemo } from 'react'
import { useStore } from 'zustand'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { createFinanceDemoSession } from './financeDemoSession'

let activeSession

export default function useFinanceDemoSession(today) {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const scope = JSON.stringify([memberId, epoch, storeId, today])
  const session = useMemo(() => activeSession?.scope === scope ? activeSession.store : createFinanceDemoSession(today), [scope, today])
  useEffect(() => { activeSession = { scope, store: session } }, [scope, session])
  return useStore(session)
}
