-- 민감 정보 잠금 비밀번호 · 간편 로그인 기기 (#526)
--   잠금 설정(사용 여부 · 잠글 화면)은 이미 있는 member.lock_settings 에 저장한다
--   잠금 비밀번호는 회원마다 하나. 틀린 횟수가 5번이 되면 다시 설정할 때까지 쓸 수 없다
ALTER TABLE member
  ADD COLUMN lock_pin_hash     VARCHAR(255),
  ADD COLUMN lock_pin_failures SMALLINT NOT NULL DEFAULT 0 CHECK (lock_pin_failures BETWEEN 0 AND 5);

COMMENT ON COLUMN member.lock_pin_hash IS '잠금 비밀번호 6자리의 단방향 해시. 설정 전에는 NULL';
COMMENT ON COLUMN member.lock_pin_failures IS '잠금 비밀번호를 연속으로 틀린 횟수. 5가 되면 다시 설정해야 한다';

-- member_lock_device: 잠금 비밀번호만으로 로그인할 수 있게 등록한 기기
--   기기 키 원문은 기기에만 있고, 서버에는 HMAC 값만 둔다
--   credential_version 은 등록할 때의 자격 버전. 계정 비밀번호가 바뀌면 달라져 그 기기로는 로그인할 수 없다
CREATE TABLE member_lock_device (
  device_id           UUID PRIMARY KEY,
  member_id           BIGINT NOT NULL REFERENCES member (member_id) ON DELETE CASCADE,
  key_hash            VARCHAR(64) NOT NULL,
  credential_version  VARCHAR(64) NOT NULL,
  created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_used_at        TIMESTAMPTZ
);

CREATE INDEX idx_member_lock_device_member ON member_lock_device (member_id);

COMMENT ON TABLE member_lock_device IS '잠금 비밀번호로 로그인할 수 있게 등록한 기기';
COMMENT ON COLUMN member_lock_device.device_id IS '기기 ID. 기기 키 앞부분';
COMMENT ON COLUMN member_lock_device.member_id IS '회원 ID';
COMMENT ON COLUMN member_lock_device.key_hash IS '기기 키의 HMAC 값 (원문은 저장하지 않음)';
COMMENT ON COLUMN member_lock_device.credential_version IS '등록할 때의 자격 버전. 계정 비밀번호가 바뀌면 이 기기는 무효';
COMMENT ON COLUMN member_lock_device.created_at IS '등록 시각';
COMMENT ON COLUMN member_lock_device.last_used_at IS '마지막 간편 로그인 시각';
