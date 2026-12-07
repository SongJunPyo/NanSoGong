import { useEffect, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, Toggle } from '@/components/common/ui'
import AuthField from '@/components/auth/AuthField'
import { toast } from '@/components/ui/toast'
import { LOCK_SCREENS, lockDevice, lockDeviceId, registerLockDevice, removeLockDevice } from '@/api/lock'
import { useChangeLockPin, useLockDevices, useLockSettings, useSaveLockSettings } from '@/hooks/useLockSettings'
import { formatLockDeviceDate, LOCK_SCREEN_LABELS } from '@/utils/lock'

/**
 * 56 민감 정보 잠금: 사용 여부 · 잠글 화면 · 잠금 비밀번호 · 이 기기 간편 로그인 · 등록 기기 목록 (#526)
 * 화면 잠금이다: 잠근 화면에 들어갈 때 비밀번호를 묻고, 서버 API 는 잠금 여부를 따로 보지 않는다
 */
export default function LockSettingsPage() {
  const settings = useLockSettings()
  const devices = useLockDevices({ enabled: Boolean(settings.data?.pinSet) })
  const cache = useQueryClient()
  const save = useSaveLockSettings()
  const [pinFormOpen, setPinFormOpen] = useState(false)
  const [deviceKey, setDeviceKey] = useState(() => lockDevice.get())
  const [deviceBusy, setDeviceBusy] = useState(false)
  const data = settings.data

  // 5번 틀리면 서버가 등록 기기를 모두 풀었으니 이 기기의 키도 지운다
  useEffect(() => {
    if (data?.pinLocked) lockDevice.forget()
  }, [data?.pinLocked])

  // 다른 기기에서 해제했거나 90일 동안 쓰지 않아 풀린 등록은 켜진 것으로 보이지 않게 한다.
  // 키는 여기서 지우지 않는다: 등록 직후 목록을 다시 받기 전에 새 키를 지울 수 있다. 풀린 키는 간편 로그인 401 때 지운다
  const released = Boolean(deviceKey) && devices.isSuccess && !devices.isFetching
    && !devices.data.some((device) => device.deviceId === lockDeviceId(deviceKey))
  const refreshDevices = () => cache.invalidateQueries({ queryKey: ['lock-devices'] })

  if (settings.isPending) return <Screen title="민감 정보 잠금"><p role="status" className="text-label text-ink-sub">설정을 불러오는 중이에요.</p></Screen>
  if (settings.error) return <Screen title="민감 정보 잠금"><p role="alert" className="text-label text-danger">{settings.error.message}</p><Button variant="text" onClick={() => settings.refetch()}>다시 불러오기</Button></Screen>

  const update = (next) => save.mutate({ enabled: data.enabled, screens: data.screens, ...next }, {
    onError: (error) => toast(error.message, { tone: 'error' }),
  })
  const toggleScreen = (screen, on) => update({ screens: on ? [...data.screens, screen] : data.screens.filter((s) => s !== screen) })

  async function toggleDevice(on) {
    setDeviceBusy(true)
    try {
      if (on) {
        const { deviceKey: key } = await registerLockDevice()
        lockDevice.save(key)
        setDeviceKey(key)
      } else {
        const key = lockDevice.get()
        lockDevice.forget()
        setDeviceKey(null)
        if (key) await removeLockDevice(key)
      }
    } catch (error) {
      toast(error.message, { tone: 'error' })
    } finally {
      setDeviceBusy(false)
      refreshDevices()
    }
  }

  async function removeDevice(deviceId) {
    setDeviceBusy(true)
    try {
      await removeLockDevice(deviceId)
      if (deviceId === lockDeviceId(lockDevice.get())) {
        lockDevice.forget()
        setDeviceKey(null)
      }
      toast('기기 등록을 해제했어요.')
    } catch (error) {
      toast(error.message, { tone: 'error' })
    } finally {
      setDeviceBusy(false)
      refreshDevices()
    }
  }

  return (
    <Screen title="민감 정보 잠금">
      {data.pinLocked && (
        <p role="alert" className="rounded-input bg-warning-bg px-3 py-2 text-caption text-amber-800">
          잠금 비밀번호를 5번 틀렸어요. 아래에서 잠금 비밀번호를 다시 정해 주세요.
        </p>
      )}
      <Card tone="line" pad="px-4 py-1">
        <Toggle
          label="민감 정보 잠금 사용"
          desc={data.pinSet ? '선택한 화면에 들어갈 때 비밀번호를 물어봐요' : '먼저 잠금 비밀번호를 정해 주세요'}
          checked={data.enabled}
          disabled={!data.pinSet || save.isPending}
          onChange={(on) => update({ enabled: on })}
        />
      </Card>
      <p className="text-[13px] font-bold text-ink-mute">잠글 화면</p>
      <Card tone="line" pad="px-4 py-1" gap="gap-0">
        {LOCK_SCREENS.map((screen) => (
          <Toggle
            key={screen}
            label={LOCK_SCREEN_LABELS[screen]}
            checked={data.screens.includes(screen)}
            disabled={save.isPending}
            onChange={(on) => toggleScreen(screen, on)}
          />
        ))}
      </Card>
      <Card tone="line" pad="px-4 py-1">
        <Toggle
          label="이 기기에서 잠금 비밀번호로 로그인"
          desc="다음 로그인 때 아이디 · 비밀번호 대신 6자리만 눌러요"
          checked={Boolean(deviceKey) && !released && !data.pinLocked}
          disabled={!data.pinSet || data.pinLocked || deviceBusy}
          onChange={toggleDevice}
        />
      </Card>
      {data.pinSet && !data.pinLocked && (
        <LockDeviceList
          query={devices}
          currentId={lockDeviceId(deviceKey)}
          busy={deviceBusy}
          onRemove={removeDevice}
        />
      )}
      {pinFormOpen ? (
        <PinForm
          hadPin={data.pinSet}
          onDone={async () => {
            setPinFormOpen(false)
            // 잠금 비밀번호를 바꾸면 서버가 등록 기기를 모두 푼다 → 쓰던 기기는 다시 등록한다
            const hadDevice = Boolean(lockDevice.get())
            lockDevice.forget()
            setDeviceKey(null)
            if (hadDevice) await toggleDevice(true)
            else refreshDevices()
          }}
          onCancel={() => setPinFormOpen(false)}
        />
      ) : (
        <Button variant="secondary" onClick={() => setPinFormOpen(true)}>
          {data.pinSet ? '잠금 비밀번호 변경' : '잠금 비밀번호 정하기'}
        </Button>
      )}
    </Screen>
  )
}

/** 간편 로그인을 등록한 기기. 잃어버린 휴대폰은 여기서 해제한다 */
function LockDeviceList({ query, currentId, busy, onRemove }) {
  return (
    <>
      <p className="text-[13px] font-bold text-ink-mute">간편 로그인 등록 기기</p>
      <Card tone="line" pad="px-4 py-3" gap="gap-0">
        {query.isPending && <p role="status" className="py-1 text-label text-ink-sub">기기 목록을 불러오는 중이에요.</p>}
        {query.error && (
          <p role="alert" className="py-1 text-label text-danger">
            {query.error.message} <button type="button" className="font-bold underline" onClick={() => query.refetch()}>다시 불러오기</button>
          </p>
        )}
        {query.data?.length === 0 && <p className="py-1 text-label text-ink-sub">등록한 기기가 없어요.</p>}
        <ul className="divide-y divide-line">
          {query.data?.map((device) => {
            const lastUsed = formatLockDeviceDate(device.lastUsedAt)
            return (
              <li key={device.deviceId} className="flex items-center gap-3 py-2">
                <div className="min-w-0 flex-1">
                  <p className="text-label font-bold text-ink">{device.deviceId === currentId ? '이 기기' : '다른 기기'}</p>
                  <p className="text-caption text-ink-sub">
                    등록 {formatLockDeviceDate(device.createdAt)} · {lastUsed ? `마지막 사용 ${lastUsed}` : '아직 사용 안 함'}
                  </p>
                </div>
                <Button variant="text" full={false} disabled={busy} onClick={() => onRemove(device.deviceId)}>해제</Button>
              </li>
            )
          })}
        </ul>
      </Card>
      <p className="text-caption text-ink-mute">90일 동안 간편 로그인에 쓰지 않은 기기는 자동으로 해제돼요.</p>
    </>
  )
}

/** 휴대폰을 잠깐 빌린 사람이 바꾸지 못하게 계정 비밀번호를 함께 받는다 */
function PinForm({ hadPin, onDone, onCancel }) {
  const change = useChangeLockPin()
  const [password, setPassword] = useState('')
  const [pin, setPin] = useState('')
  const [confirm, setConfirm] = useState('')
  const [error, setError] = useState(null)
  const digits = (value) => value.replace(/[^0-9]/g, '').slice(0, 6)

  function submit(event) {
    event.preventDefault()
    if (!password) return setError('계정 비밀번호를 입력해 주세요.')
    if (pin.length !== 6) return setError('잠금 비밀번호는 숫자 6자리예요.')
    if (pin !== confirm) return setError('잠금 비밀번호 확인이 맞지 않아요.')
    setError(null)
    change.mutate({ password, pin }, {
      onSuccess: () => { toast(hadPin ? '잠금 비밀번호를 바꿨어요.' : '잠금 비밀번호를 정했어요.'); onDone() },
      onError: (failure) => setError(failure.message),
    })
  }

  return (
    <Card tone="line">
      <form noValidate onSubmit={submit} className="space-y-4">
        <AuthField label="계정 비밀번호" type="password" autoComplete="current-password" value={password} disabled={change.isPending} onChange={(e) => setPassword(e.target.value)} />
        <AuthField label="새 잠금 비밀번호 (숫자 6자리)" type="password" inputMode="numeric" autoComplete="off" value={pin} disabled={change.isPending} onChange={(e) => setPin(digits(e.target.value))} />
        <AuthField label="새 잠금 비밀번호 확인" type="password" inputMode="numeric" autoComplete="off" value={confirm} disabled={change.isPending} onChange={(e) => setConfirm(digits(e.target.value))} />
        {error && <p role="alert" className="text-label text-danger">{error}</p>}
        <ButtonRow>
          <Button variant="outline" onClick={onCancel} disabled={change.isPending}>취소</Button>
          <Button type="submit" disabled={change.isPending}>{change.isPending ? '저장 중…' : '저장'}</Button>
        </ButtonRow>
      </form>
    </Card>
  )
}
