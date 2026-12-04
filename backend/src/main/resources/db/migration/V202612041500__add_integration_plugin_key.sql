-- 토스 POS 플러그인 키를 연동(매장)마다 따로 발급한다 (#393 리뷰). 원문은 저장하지 않고 SHA-256 16진수만 둔다
ALTER TABLE integration
    ADD COLUMN plugin_key_hash      VARCHAR(64),
    ADD COLUMN plugin_key_issued_at TIMESTAMPTZ;

CREATE UNIQUE INDEX uq_integration_plugin_key_hash ON integration (plugin_key_hash);

COMMENT ON COLUMN integration.plugin_key_hash IS '토스 POS 플러그인 키의 SHA-256(16진수 64자). 원문은 발급 응답으로 한 번만 보여 주고 저장하지 않는다. 다시 발급하면 바뀌고, 연결을 해제하면 지운다';
COMMENT ON COLUMN integration.plugin_key_issued_at IS '플러그인 키를 마지막으로 발급한 시각. 키가 없으면 NULL';
