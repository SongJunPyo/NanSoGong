import { useEffect, useRef, useState } from 'react'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, H2, P } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { useMallConnectActions } from '@/features/integration/mallConnectQueries'
import { connectedMessage } from '@/features/integration/mallConnectModel'

/**
 * 53-3 쇼핑몰 연결 콜백 (#465). 쇼핑몰 허락 화면이 ?code=&state= (취소면 ?error=access_denied) 를 붙여 돌려보낸다.
 * code · state 를 서버에 한 번만 보낸다 (StrictMode 의 두 번 실행 · 새로고침으로 같은 state 를 다시 쓰면 서버가 400).
 */
export default function MallConnectCallbackPage() {
  const { mallKey } = useParams()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const { ready, complete } = useMallConnectActions()
  const sent = useRef(false)
  const code = params.get('code')
  const state = params.get('state')
  const [error, setError] = useState(() => {
    if (params.get('error') === 'access_denied') return '연결을 취소했어요.'
    if (!code || !state) return '연결 정보가 없어요. 외부 쇼핑몰 연동에서 다시 연결해 주세요.'
    return ''
  })

  useEffect(() => {
    if (!ready || sent.current || error) return
    sent.current = true
    complete.mutateAsync({ mallKey, state, code })
      .then((mall) => {
        toast(connectedMessage(mall.mallName))
        navigate('/settings/integrations/malls', { replace: true })
      })
      .catch((err) => setError(err.message))
  }, [ready, code, state, mallKey, error, complete, navigate])

  return (
    <Screen title="쇼핑몰 연결">
      {error ? (
        <Card>
          <H2>{error}</H2>
          <P>설정 &gt; 외부 쇼핑몰 연동에서 언제든 다시 연결할 수 있어요.</P>
          <Button onClick={() => navigate('/settings/integrations/malls', { replace: true })}>외부 쇼핑몰 연동으로</Button>
        </Card>
      ) : (
        <SkeletonCard lines={2} />
      )}
    </Screen>
  )
}
