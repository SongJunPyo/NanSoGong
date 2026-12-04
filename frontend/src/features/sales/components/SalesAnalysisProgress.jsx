import { useEffect, useState } from 'react'
import AiThinking from '@/components/common/AiThinking'
import { ButtonLoading } from '@/components/ui/loading'

/** 문구만 순환한다. 완료 여부와 진행 상태는 서버 작업 조회로만 정한다. */
export default function SalesAnalysisProgress({ status, task = 'DIAGNOSIS' }) {
  const [tick, setTick] = useState(0)
  useEffect(() => {
    const timer = setInterval(() => setTick((value) => value + 1), 10000)
    return () => clearInterval(timer)
  }, [])
  const waiting = status === 'STARTING' || status === 'PENDING'
  const actions = task === 'ACTIONS'
  const label = actions ? '운영 제안을 생성하고 있어요…' : '원인을 분석하고 있어요…'
  const messages = [
    status === 'STARTING' ? 'AI 요청을 전달하고 있어요…' : waiting ? 'AI 작업을 접수했어요. 곧 시작해요…' : actions ? '선택한 주제에 맞는 운영 제안을 만들고 있어요…' : '매출 · 주문 · 비용 자료에서 가능한 원인을 살펴보고 있어요…',
    waiting ? 'AI 작업 시작을 기다리고 있어요…' : actions ? '원인 진단과 매장 자료를 바탕으로 제안을 작성하고 있어요…' : '매출 변화와 함께 나타난 요인을 분석하고 있어요…',
    waiting ? '아직 시작을 기다리고 있어요. 조금만 더 기다려 주세요…' : actions ? '운영 제안 생성에 시간이 조금 더 필요해요. 기다려 주세요…' : '원인 분석에 시간이 조금 더 필요해요. 기다려 주세요…',
    '완료되면 분석 결과를 바로 보여드릴게요…',
  ]
  const index = tick < messages.length ? tick : 2 + (tick - 2) % 2
  return <div className="flex flex-col gap-5 py-2">
    <ButtonLoading loading loadingText={waiting ? 'AI 작업을 기다리는 중…' : label} />
    <div className="flex justify-center py-3"><AiThinking state={waiting ? 'working' : 'solving'} size={64} showLabel label={messages[index]} className="text-center" /></div>
  </div>
}
