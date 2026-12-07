import { Link } from 'react-router-dom'
import { Coffee } from 'lucide-react'
import { Card } from '@/components/common/ui'
import SignupProgress from './SignupProgress'
import { useAuthCapabilities } from '@/hooks/useAuthCapabilities'

export default function AuthLayout({ title, description, step, showVerificationNotice = true, brandIcon, children }) {
  const capabilities = useAuthCapabilities()
  return (
    <main className="mx-auto flex w-full max-w-[393px] flex-col gap-8 px-5 py-10">
      <aside className="min-w-0">
        <Link to="/login" className="inline-flex items-center gap-2.5 text-ink">
          <span className={`flex size-10 shrink-0 items-center justify-center overflow-hidden rounded-input ${brandIcon ? 'bg-white' : 'bg-woori-tint text-woori-deep'}`}>{brandIcon ?? <Coffee size={22} aria-hidden="true" />}</span>
          <span><strong className="block text-[24px] font-extrabold tracking-[-0.045em] text-[#79502e]">난소공</strong><span className="text-caption text-ink-sub">AI 매장 운영 에이전트</span></span>
        </Link>
      </aside>
      <Card tone="line" pad="p-0" gap="gap-6" className="border-0">
        {step && <SignupProgress step={step} />}
        <div><h1 className="text-h1 font-bold text-ink">{title}</h1>{description && <p className="mt-2 text-label text-ink-sub">{description}</p>}</div>
        {(showVerificationNotice || capabilities.error) && <div role="note" className="rounded-input bg-warning-bg px-3 py-2 text-caption leading-relaxed text-amber-800">
          {capabilities.error ? capabilities.error.message : capabilities.data?.verificationMode === 'MOCK' ? '휴대전화는 개발용 인증이며 실제 문자는 발송되지 않아요.' : capabilities.data?.smsReady ? '문자로 받은 번호를 확인해요. 통신사 명의·실명 확인은 진행하지 않아요.' : capabilities.isPending ? '휴대전화 인증 설정을 확인하고 있어요.' : 'SMS 발신번호 등록과 인증 설정을 준비 중이에요.'}
        </div>}
        {capabilities.error && <button type="button" onClick={() => capabilities.refetch()} className="min-h-10 text-left text-label font-bold text-woori-deep">인증 설정 다시 확인</button>}
        {children}
      </Card>
    </main>
  )
}
