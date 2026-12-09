import { Component } from 'react'

/** 화면 하나가 그리다 죽어도 앱 전체가 빈 화면이 되지 않게 그 자리에만 안내를 띄운다. 다른 주소로 가면 다시 그린다. */
export default class ScreenErrorBoundary extends Component {
  state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  componentDidUpdate(prev) {
    if (this.state.failed && prev.pathname !== this.props.pathname) this.setState({ failed: false })
  }

  componentDidCatch(error, info) {
    console.error(error, info.componentStack)
  }

  render() {
    if (!this.state.failed) return this.props.children
    return (
      <main role="alert" className="flex min-h-dvh flex-col items-center justify-center gap-3 p-8 text-center">
        <p className="text-h2 font-bold text-ink">화면을 표시하지 못했어요</p>
        <p className="text-label text-ink-sub">잠시 뒤 다시 시도해 주세요.</p>
        <div className="mt-2 flex gap-2">
          <button type="button" onClick={() => window.location.reload()} className="h-11 rounded-button bg-woori-blue px-5 text-label font-bold text-white">다시 시도</button>
          <a href="/" className="flex h-11 items-center rounded-button bg-surface-muted px-5 text-label font-bold text-ink">홈으로</a>
        </div>
      </main>
    )
  }
}
