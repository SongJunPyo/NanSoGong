import { useRef, useState } from 'react'
import { Check, Pencil } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import dalba from '@/assets/profile/dalba.png'
import pinkChick from '@/assets/profile/pink-chick.png'
import blueBee from '@/assets/profile/blue-bee.png'
import pinkBee from '@/assets/profile/pink-bee.png'
import blueBear from '@/assets/profile/blue-bear.png'
import brownBear from '@/assets/profile/brown-bear.png'

const AVATARS = [
  { id: 'dalba', label: '달바', src: dalba },
  { id: 'pink-chick', label: '분홍 병아리', src: pinkChick },
  { id: 'blue-bee', label: '파란 벌', src: blueBee },
  { id: 'pink-bee', label: '분홍 벌', src: pinkBee },
  { id: 'blue-bear', label: '파란 곰', src: blueBear },
  { id: 'brown-bear', label: '갈색 곰', src: brownBear },
]
const DEFAULT_AVATAR = AVATARS[0]
const storageKey = (memberId) => `nansogong-profile-avatar:${memberId}`

function readAvatar(memberId) {
  if (!memberId) return DEFAULT_AVATAR
  try {
    const saved = window.localStorage.getItem(storageKey(memberId))
    return AVATARS.find((avatar) => avatar.id === saved) ?? DEFAULT_AVATAR
  } catch {
    return DEFAULT_AVATAR
  }
}

/** 프로필 API가 없어 이미지 선택 ID만 이 브라우저에 회원별로 보관한다. */
export default function SettingsProfileAvatar({ memberId }) {
  const [avatar, setAvatar] = useState(() => readAvatar(memberId))
  const [open, setOpen] = useState(false)
  const [error, setError] = useState(null)
  const trigger = useRef(null)
  const changeOpen = (next) => {
    setOpen(next)
    setError(null)
    if (!next) requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true }))
  }
  const choose = (next) => {
    if (!memberId) return
    try {
      window.localStorage.setItem(storageKey(memberId), next.id)
    } catch {
      setError('프로필을 저장하지 못했어요. 다시 선택해 주세요.')
      return
    }
    setAvatar(next)
    changeOpen(false)
  }

  return <>
    <button ref={trigger} type="button" disabled={!memberId} aria-label={`프로필 이미지 변경, 현재 ${avatar.label}`} aria-haspopup="dialog" aria-expanded={open} onClick={() => changeOpen(true)}
      className="relative size-11 shrink-0 cursor-pointer rounded-full transition-shadow hover:ring-2 hover:ring-woori-blue/30 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:cursor-default">
      <img src={avatar.src} alt="" width={44} height={44} draggable={false} className="size-full rounded-full object-cover" />
      <span aria-hidden="true" className="absolute -right-0.5 -bottom-0.5 grid size-4 place-items-center rounded-full bg-white text-ink-sub ring-1 ring-line"><Pencil size={9} /></span>
    </button>
    <Sheet open={open} onOpenChange={changeOpen} title="프로필 선택">
      <div role="group" aria-label="프로필 이미지" className="grid grid-cols-3 gap-4 pt-2 pb-6">
        {AVATARS.map((option) => {
          const selected = option.id === avatar.id
          return <button key={option.id} type="button" aria-label={option.label} aria-pressed={selected} onClick={() => choose(option)}
            className={`relative aspect-square min-w-0 cursor-pointer rounded-full border-2 p-1 transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue ${selected ? 'border-woori-blue' : 'border-transparent hover:border-woori-blue/30'}`}>
            <img src={option.src} alt="" width={104} height={104} draggable={false} className="size-full rounded-full object-cover" />
            {selected && <span aria-hidden="true" className="absolute right-1 bottom-1 grid size-6 place-items-center rounded-full bg-woori-blue text-white ring-2 ring-white"><Check size={15} strokeWidth={2.5} /></span>}
          </button>
        })}
      </div>
      {error && <p role="alert" className="pb-4 text-caption text-danger">{error}</p>}
    </Sheet>
  </>
}
