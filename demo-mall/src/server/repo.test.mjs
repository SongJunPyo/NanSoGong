// DB 흐름 테스트 (#482): 실제 PostgreSQL 로 주문서 · 결제 규칙을 확인한다.
// TEST_DATABASE_URL 이 없으면 건너뛴다. 예:
//   docker run -d --name demo-mall-pg -p 55433:5432 -e POSTGRES_PASSWORD=demo -e POSTGRES_DB=mall postgres:17-alpine
//   TEST_DATABASE_URL=postgres://postgres:demo@localhost:55433/mall npm test
// 매번 새 mall 이름을 써서 다른 데이터와 섞이지 않게 하고, 끝나면 지운다.
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

const URL_ = process.env.TEST_DATABASE_URL;
const MALL = `test-${process.pid}-${Date.now() % 100000}`;
const NOW = Date.parse('2026-12-08T01:00:00Z');
const MIN = 60 * 1000;

const ITEM = { dealNo: 'D1', productNo: 'P1', sellerId: 'S1', sellerName: '판매자', name: '우유', optionName: null, quantity: 3, basePrice: 1000, salesPrice: 900, expectedDeliveryDate: '2026-12-09' };
const input = (source = 'CART') => () => ({ source, items: [ITEM], amounts: { total: 2700 }, addressId: 'AD1' });
const ADDRESS = { id: 'AD1', label: '매장', address1: '가상로 12', address2: '1층', isDefault: true };

describe('repo (DB)', { skip: !URL_ && 'TEST_DATABASE_URL 없음' }, () => {
  let repo;
  let db;

  before(async () => {
    process.env.DATABASE_URL = URL_;
    db = await import('./db.js');
    repo = await import('./repo.js');
    await db.query(await readFile(new URL('../../db/schema.sql', import.meta.url), 'utf8'));
    for (const loginId of ['cafe01', 'cafe02']) {
      await repo.createMember(MALL, { loginId, passwordHash: 'x', name: loginId, phone: '010', email: 'a@b.c', addresses: [ADDRESS] });
    }
    await repo.updateMember(MALL, 'cafe01', { connectReturnUrl: 'https://app.example.com/orders/checkout/return' });
  });

  after(async () => {
    if (!db) return;
    await db.query('DELETE FROM mall_member WHERE mall = $1', [MALL]);
    await db.pool().end();
  });

  test('실행기가 만든 주문서를 다른 기기(같은 계정)에서 읽고 결제까지 한다', async () => {
    await repo.updateMember(MALL, 'cafe01', { cart: [{ dealNo: 'D1', quantity: 5, selected: true }] });
    const ck = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    assert.equal(ck.returnUrl, 'https://app.example.com/orders/checkout/return');

    const seen = await repo.getCheckout(MALL, ck.id);
    assert.equal(seen.status, 'OPEN');
    assert.equal(seen.memberId, 'cafe01');

    const placed = await repo.placeOrder(MALL, 'cafe01', ck.id, 'TOSS_PAY', NOW + MIN);
    assert.equal(placed.ok, true);
    const paid = await repo.completePayment(MALL, 'cafe01', placed.orderNo, NOW + 2 * MIN);
    assert.deepEqual(paid, { ok: true });

    const [order] = await repo.listOrders(MALL, 'cafe01');
    assert.equal(order.checkoutId, ck.id);
    assert.equal(order.paymentStatus, 'PAID');
    assert.equal(order.address.id, 'AD1');
    const member = await repo.getMember(MALL, 'cafe01');
    assert.deepEqual(member.cart, [{ dealNo: 'D1', quantity: 2, selected: true }]);   // 결제한 3개만 빠진다
    assert.equal(member.defaultPayment, 'TOSS_PAY');
  });

  test('장바구니 저장이 커밋 전이면 주문서는 그 저장을 기다렸다가 담긴 장바구니로 만든다', async () => {
    await repo.updateMember(MALL, 'cafe01', { cart: [] });
    const saving = await db.pool().connect();
    try {
      await saving.query('BEGIN');
      await saving.query('SELECT 1 FROM mall_member WHERE mall = $1 AND login_id = $2 FOR UPDATE', [MALL, 'cafe01']);
      await saving.query('UPDATE mall_member SET cart = $3 WHERE mall = $1 AND login_id = $2',
        [MALL, 'cafe01', JSON.stringify([{ dealNo: 'D1', quantity: 3, selected: true }])]);
      const creating = repo.createCheckout(MALL, 'cafe01', (m) => ({ source: 'CART', items: m.cart, amounts: {}, addressId: 'AD1' }), NOW);
      await new Promise((r) => setTimeout(r, 100));
      await saving.query('COMMIT');
      const ck = await creating;
      assert.deepEqual(ck.items, [{ dealNo: 'D1', quantity: 3, selected: true }]);
    } finally {
      saving.release();
    }
  });

  test('줄을 만들 수 없으면(code) 주문서를 만들지 않고 이전 주문서도 그대로 둔다', async () => {
    const open = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    const res = await repo.createCheckout(MALL, 'cafe01', () => ({ code: 'ADDRESS_REQUIRED', message: '배송지' }), NOW);
    assert.deepEqual(res, { code: 'ADDRESS_REQUIRED', message: '배송지' });
    assert.equal((await repo.getCheckout(MALL, open.id)).status, 'OPEN');
  });

  test('다른 계정은 주문 · 결제를 할 수 없다', async () => {
    const ck = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    assert.deepEqual(await repo.placeOrder(MALL, 'cafe02', ck.id, 'TOSS_PAY', NOW), { ok: false, code: 'OTHER_ACCOUNT' });
    const placed = await repo.placeOrder(MALL, 'cafe01', ck.id, 'TOSS_PAY', NOW);
    assert.deepEqual(await repo.completePayment(MALL, 'cafe02', placed.orderNo, NOW), { ok: false, code: 'OTHER_ACCOUNT' });
  });

  test('30분이 지난 주문서는 주문 · 결제할 수 없다', async () => {
    const late = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    assert.deepEqual(await repo.placeOrder(MALL, 'cafe01', late.id, 'TOSS_PAY', NOW + 30 * MIN), { ok: false, code: 'EXPIRED' });

    const ck = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    const placed = await repo.placeOrder(MALL, 'cafe01', ck.id, 'TOSS_PAY', NOW + 29 * MIN);
    assert.deepEqual(await repo.completePayment(MALL, 'cafe01', placed.orderNo, NOW + 30 * MIN), { ok: false, code: 'EXPIRED' });
  });

  test('같은 링크를 동시에 두 번 눌러도 주문 · 결제는 한 번', async () => {
    const ck = await repo.createCheckout(MALL, 'cafe01', input('DIRECT'), NOW);
    const places = await Promise.all([1, 2].map(() => repo.placeOrder(MALL, 'cafe01', ck.id, 'TOSS_PAY', NOW)));
    assert.equal(places.filter((r) => r.ok).length, 1);
    assert.deepEqual(places.find((r) => !r.ok), { ok: false, code: 'NOT_OPEN' });

    const { orderNo } = places.find((r) => r.ok);
    const pays = await Promise.all([1, 2].map(() => repo.completePayment(MALL, 'cafe01', orderNo, NOW)));
    assert.equal(pays.filter((r) => r.ok).length, 1);
    const orders = (await repo.listOrders(MALL, 'cafe01')).filter((o) => o.checkoutId === ck.id);
    assert.deepEqual(orders.map((o) => o.paymentStatus), ['PAID']);
  });

  test('새 주문서를 만들면 결제 안 된 이전 주문서는 만료되고 결제 중이던 주문은 취소된다', async () => {
    const first = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    const second = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    const placed = await repo.placeOrder(MALL, 'cafe01', second.id, 'TOSS_PAY', NOW);
    const third = await repo.createCheckout(MALL, 'cafe01', input(), NOW);

    assert.equal((await repo.getCheckout(MALL, first.id)).status, 'EXPIRED');
    assert.equal((await repo.getCheckout(MALL, second.id)).status, 'EXPIRED');
    assert.equal((await repo.getCheckout(MALL, third.id)).status, 'OPEN');
    assert.equal((await repo.getOrder(MALL, placed.orderNo)).paymentStatus, 'CANCELED');
    assert.deepEqual(await repo.completePayment(MALL, 'cafe01', placed.orderNo, NOW), { ok: false, code: 'NOT_PENDING' });
  });

  test('결제 취소하면 주문서가 다시 결제 전으로 돌아가 다시 주문할 수 있다', async () => {
    const ck = await repo.createCheckout(MALL, 'cafe01', input(), NOW);
    const placed = await repo.placeOrder(MALL, 'cafe01', ck.id, 'KAKAO_PAY', NOW);
    assert.deepEqual(await repo.cancelPayment(MALL, 'cafe01', placed.orderNo), { ok: true, checkoutId: ck.id });
    assert.equal((await repo.getCheckout(MALL, ck.id)).status, 'OPEN');
    const again = await repo.placeOrder(MALL, 'cafe01', ck.id, 'KAKAO_PAY', NOW);
    assert.equal(again.ok, true);
  });

  test('세션: 만든 토큰으로 계정을 찾고, 지우면 못 찾는다. 다른 쇼핑몰 이름으로는 못 쓴다', async () => {
    const token = await repo.createSession(MALL, 'cafe01');
    assert.equal(await repo.sessionLoginId(MALL, token), 'cafe01');
    assert.equal(await repo.sessionLoginId('other-mall', token), null);
    await repo.deleteSession(token);
    assert.equal(await repo.sessionLoginId(MALL, token), null);
  });
});
