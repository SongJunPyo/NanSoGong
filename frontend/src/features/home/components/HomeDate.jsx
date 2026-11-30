import { formatStoreDate } from '@/utils/format'

/**
 * 홈 날짜
 *   헤더(기본): 넓은 화면에서 오른쪽 위. 좁은 휴대폰에서는 제목('오늘의 매장 운영')이 잘려서 헤더에서는 숨긴다
 *   inline: 휴대폰에서 인사 줄의 영업시간 앞에 붙는 날짜 (sm 이상에서는 헤더에 있으니 숨긴다)
 */
export default function HomeDate({ inline = false }) {
  if (inline) return <span className="num text-label font-bold text-ink sm:hidden">{formatStoreDate()}</span>
  return <span className="num hidden shrink-0 text-[17px] font-bold whitespace-nowrap text-ink sm:inline lg:text-[18px]">{formatStoreDate()}</span>
}
