import loadingMascot from '@/assets/session-loading.gif'

export default function SessionLoading() {
  return (
    <main role="status" aria-live="polite" aria-busy="true" className="flex min-h-dvh flex-col items-center justify-center gap-3 bg-white px-6">
      <img src={loadingMascot} alt="" width="640" height="360" className="w-72 max-w-full object-contain sm:w-80" />
      <p className="text-label font-medium text-ink-sub">로딩중...</p>
    </main>
  )
}
