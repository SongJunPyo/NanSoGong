import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import AuthLayout from '@/components/auth/AuthLayout'
import AuthField from '@/components/auth/AuthField'
import AuthButton from '@/components/auth/AuthButton'
import PinPad from '@/components/auth/PinPad'
import { lockDevice } from '@/api/lock'
import { useLogin, useMyStores } from '@/hooks/useAuthSession'
import { useAuthStore } from '@/store/useAuthStore'
import { loginDestination } from '@/utils/auth'
import { useSignupStore } from '@/store/useSignupStore'
import { useSessionRestore } from '@/hooks/useSessionRestore'
import SessionLoading from '@/components/auth/SessionLoading'
import dalbaLogin from '@/assets/dalba-login.png'

export default function LoginPage() {
  const location = useLocation()
  const [loginId, setLoginId] = useState(() => location.state?.loginId ?? '')
  const [password, setPassword] = useState('')
  const [errors, setErrors] = useState({})
  const login = useLogin()
  const restoration = useSessionRestore()
  const user = useAuthStore(state => state.user)
  const stores = useMyStores()
  const navigate = useNavigate()
  useEffect(() => {
    if (restoration.ready && user && stores.data) navigate(loginDestination(stores.data), { replace: true })
  }, [restoration.ready, user, stores.data, navigate])
  const [rememberMe, setRememberMe] = useState(false)
  // 잠금 비밀번호로 등록한 기기면 6자리 입력을 먼저 보여 준다 (#526)
  const [deviceKey, setDeviceKey] = useState(() => lockDevice.get())
  const [pinMode, setPinMode] = useState(() => Boolean(lockDevice.get()))
  const [pin, setPin] = useState('')
  function changePin(next) {
    setPin(next)
    login.clearError()
    if (next.length < 6) return
    login.submit({ deviceKey, pin: next, rememberMe }, {
      onError: () => {
        setPin('')
        // 등록이 풀렸으면 useLogin 이 기기 키를 지웠다 → 아이디 로그인으로 돌아간다
        if (!lockDevice.get()) { setDeviceKey(null); setPinMode(false) }
      },
    })
  }
  function submit(event) {
    event.preventDefault()
    const next = {}
    if (!loginId.trim()) next.loginId = '아이디를 입력해 주세요.'
    if (!password) next.password = '비밀번호를 입력해 주세요.'
    setErrors(next)
    if (!Object.keys(next).length) login.submit({ loginId: loginId.trim(), password, rememberMe })
  }
  if (!restoration.ready && !restoration.error) return <SessionLoading />
  return (
    <AuthLayout title="로그인" showVerificationNotice={false} brandIcon={
      <svg viewBox="255 40 465 350" className="size-10" aria-hidden="true" focusable="false">
        <image href={dalbaLogin} width="1065" height="992" />
      </svg>
    }>
      {restoration.error && <div><p role="alert" className="text-caption text-danger">{restoration.error.message}</p><button type="button" onClick={restoration.retry} className="min-h-10 text-label text-woori-deep">다시 연결하기</button></div>}
      {location.state?.passwordReset && <p role="status" className="text-label text-success">비밀번호를 변경했어요. 새 비밀번호로 로그인해 주세요.</p>}
      {pinMode ? (
        <div className="space-y-5">
          <p className="text-center text-label text-ink-sub">잠금 비밀번호 6자리를 입력하세요</p>
          <PinPad value={pin} onChange={changePin} disabled={login.pending} />
          <label className="flex items-center gap-2 text-caption text-ink-sub"><input type="checkbox" checked={rememberMe} disabled={login.pending} onChange={event => setRememberMe(event.target.checked)} />로그인 상태 유지</label>
          {login.error && <p role="alert" className="text-label text-danger">{login.error.message}</p>}
          {login.pending && <p role="status" className="text-center text-label text-ink-sub">로그인 중…</p>}
          <button type="button" onClick={() => { setPinMode(false); setPin(''); login.clearError() }} className="block w-full min-h-10 text-center text-label font-bold text-woori-blue">아이디로 로그인</button>
        </div>
      ) : <>
      <form noValidate onSubmit={submit} className="space-y-4">
        <AuthField label="아이디" name="loginId" autoComplete="username" value={loginId} disabled={login.pending} onChange={(event) => { setLoginId(event.target.value); setErrors({}); login.clearError() }} error={errors.loginId} placeholder="아이디를 입력하세요" />
        <AuthField label="비밀번호" name="password" type="password" autoComplete="current-password" value={password} disabled={login.pending} onChange={(event) => { setPassword(event.target.value); setErrors({}); login.clearError() }} error={errors.password} placeholder="비밀번호를 입력하세요" />
        <label className="flex items-center gap-2 text-caption text-ink-sub"><input type="checkbox" checked={rememberMe} disabled={login.pending} onChange={event => setRememberMe(event.target.checked)} />로그인 상태 유지</label>
        {login.error && <p role="alert" className="text-label text-danger">{login.error.message}</p>}
        <AuthButton type="submit" busy={login.pending} disabled={!restoration.ready && !restoration.error}>{login.pending ? '로그인 중…' : '로그인'}</AuthButton>
      </form>
      {deviceKey && <button type="button" onClick={() => { setPinMode(true); login.clearError() }} className="block w-full min-h-10 text-center text-label font-bold text-woori-blue">잠금 비밀번호로 로그인</button>}
      </>}
      <div className="flex flex-wrap justify-center gap-x-6 gap-y-2 text-label font-bold text-woori-blue">
        <Link to="/signup" onClick={() => useSignupStore.getState().reset()}>회원가입</Link>
        <Link to="/find-password">비밀번호 찾기</Link>
      </div>
    </AuthLayout>
  )
}
