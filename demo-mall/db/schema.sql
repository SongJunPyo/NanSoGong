-- 데모 쇼핑몰 서버 저장 (#482). 두 쇼핑몰(saebyeok · hanbaguni)이 DB 하나를 같이 쓰고 mall 칸으로 나눈다.
-- 상품 데이터는 코드(src/data/products.js)에 있다. 여러 번 돌려도 같은 결과가 되게 IF NOT EXISTS 로 만든다.
-- 적용: npm run db:setup (scripts/db-setup.mjs)

CREATE TABLE IF NOT EXISTS mall_member (
    mall                VARCHAR(20)  NOT NULL,
    login_id            VARCHAR(50)  NOT NULL,
    password_hash       VARCHAR(200) NOT NULL,          -- scrypt (src/server/password.js)
    name                VARCHAR(100) NOT NULL,
    phone               VARCHAR(30)  NOT NULL,
    email               VARCHAR(200) NOT NULL,
    addresses           JSONB        NOT NULL DEFAULT '[]',  -- 배송지 목록 [{ id, label, receiverName, …, isDefault }]
    default_payment     VARCHAR(30),                         -- 기본 결제수단 코드 (lib/payment.js)
    cart                JSONB        NOT NULL DEFAULT '[]',  -- 장바구니 줄 [{ dealNo, quantity, selected }]
    connect_return_url  VARCHAR(500),                        -- 난소공 연결 때 등록한 결제 후 돌아갈 주소 (#457 결정 11)
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (mall, login_id)
);

-- 로그인 세션. 쿠키에는 원문, DB 에는 SHA-256 해시만 둔다
CREATE TABLE IF NOT EXISTS mall_session (
    token_hash  CHAR(64)    PRIMARY KEY,
    mall        VARCHAR(20) NOT NULL,
    login_id    VARCHAR(50) NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (mall, login_id) REFERENCES mall_member (mall, login_id) ON DELETE CASCADE
);

-- 주문서. 링크 /order/checkout/{id} 로 다른 기기에서도 연다
CREATE TABLE IF NOT EXISTS mall_checkout (
    id          VARCHAR(20) PRIMARY KEY,
    mall        VARCHAR(20) NOT NULL,
    login_id    VARCHAR(50) NOT NULL,
    status      VARCHAR(10) NOT NULL CHECK (status IN ('OPEN', 'PLACED', 'EXPIRED')),
    source      VARCHAR(10) NOT NULL CHECK (source IN ('CART', 'DIRECT')),
    items       JSONB       NOT NULL,                   -- 줄 (판매자 이름 · 도착 예정일을 만든 시각으로 고정)
    amounts     JSONB       NOT NULL,
    address_id  VARCHAR(20) NOT NULL,
    return_url  VARCHAR(500),
    order_no    VARCHAR(20),                            -- PLACED 일 때 결제 중 · 결제한 주문
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (mall, login_id) REFERENCES mall_member (mall, login_id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS mall_checkout_member_idx ON mall_checkout (mall, login_id, status);

CREATE TABLE IF NOT EXISTS mall_order (
    order_no        VARCHAR(20) PRIMARY KEY,
    mall            VARCHAR(20) NOT NULL,
    login_id        VARCHAR(50) NOT NULL,
    checkout_id     VARCHAR(20) NOT NULL REFERENCES mall_checkout (id) ON DELETE CASCADE,
    items           JSONB       NOT NULL,
    amounts         JSONB       NOT NULL,
    address         JSONB,                              -- 주문 때 배송지 그대로
    payment_method  VARCHAR(30) NOT NULL,
    order_status    VARCHAR(10) NOT NULL CHECK (order_status IN ('ORDERED', 'CANCELED')),
    payment_status  VARCHAR(10) NOT NULL CHECK (payment_status IN ('PENDING', 'PAID', 'CANCELED')),
    ordered_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    paid_at         TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS mall_order_member_idx ON mall_order (mall, login_id, ordered_at DESC);
-- 주문서 하나는 한 번만 결제된다 (같은 링크를 두 번 눌러도 결제 1건)
CREATE UNIQUE INDEX IF NOT EXISTS mall_order_paid_once ON mall_order (checkout_id) WHERE payment_status = 'PAID';
