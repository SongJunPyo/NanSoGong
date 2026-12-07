import { useEffect, useMemo } from 'react'
import { useStore } from 'zustand'
import { useStoreScope } from '@/hooks/useStoreScope'
import { createFinanceDemoSession } from './financeDemoSession'

let activeSession

export default function useFinanceDemoSession(today) {
  const { memberId, epoch, storeId } = useStoreScope()
  const scope = JSON.stringify([memberId, epoch, storeId, today])
  const session = useMemo(() => activeSession?.scope === scope ? activeSession.store : createFinanceDemoSession(today), [scope, today])
  useEffect(() => { activeSession = { scope, store: session } }, [scope, session])
  return useStore(session)
}
