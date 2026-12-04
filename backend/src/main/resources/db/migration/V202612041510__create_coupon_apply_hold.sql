-- 토스 POS 플러그인이 쿠폰을 적용할 때 사용 한도 1회분을 미리 잡아 둔다 (#393 리뷰: 여러 POS 가 동시에 적용해도 한도를 넘지 않게)
-- 잡힌 것 = 아직 사용(used_order_id) · 풀기(released_at) 전이고 expires_at 이 지나지 않은 행
CREATE TABLE coupon_apply_hold (
    coupon_apply_hold_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    store_id             BIGINT NOT NULL REFERENCES store (store_id),
    integration_id       BIGINT NOT NULL REFERENCES integration (integration_id),
    coupon_id            BIGINT NOT NULL REFERENCES coupon (coupon_id),
    discount_amount      DECIMAL(19,2) NOT NULL CHECK (discount_amount > 0),
    expires_at           TIMESTAMPTZ NOT NULL,
    used_order_id        VARCHAR(100),
    released_at          TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (used_order_id IS NULL OR released_at IS NULL)
);

CREATE INDEX ix_coupon_apply_hold_coupon ON coupon_apply_hold (coupon_id, expires_at);

COMMENT ON TABLE coupon_apply_hold IS '토스 POS 플러그인 쿠폰 적용 예약. /apply 가 한도 1회분을 잡고, /use 가 사용 기록으로 바꾸고, /release 나 만료로 풀린다';
COMMENT ON COLUMN coupon_apply_hold.discount_amount IS '/apply 가 확정한 할인액(원). /use 는 이 값으로 사용 기록을 남긴다 (플러그인이 보낸 금액을 믿지 않는다)';
COMMENT ON COLUMN coupon_apply_hold.expires_at IS '이 시각이 지나면 한도 계산에서 뺀다. 지난 뒤 온 /use 도 주문이 이미 있어 기록한다';
COMMENT ON COLUMN coupon_apply_hold.used_order_id IS '이 예약으로 만든 토스 주문 ID (/use 가 채운다)';
COMMENT ON COLUMN coupon_apply_hold.released_at IS '주문을 만들지 못해 플러그인이 푼 시각 (/release)';
