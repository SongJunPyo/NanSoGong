// 데모 쇼핑몰 DB 표 만들기 + 시연 계정 넣기 (#482). 여러 번 돌려도 된다 (이미 있으면 그대로).
//   DATABASE_URL=… npm run db:setup      (또는 .env.local 에 DATABASE_URL)
// 시연 계정 cafe01 / demo1234 를 두 쇼핑몰(saebyeok · hanbaguni)에 하나씩 넣는다.
import { readFile } from 'node:fs/promises';
import pg from 'pg';
import { hashPassword } from '../src/server/password.js';

const SEED = {
  loginId: 'cafe01',
  password: 'demo1234',
  name: '한빛카페',
  phone: '010-0000-1234',
  email: 'cafe01@example.com',
  addresses: [{
    id: 'AD1',
    label: '매장',
    receiverName: '한빛카페',
    receiverPhone: '010-0000-1234',
    address1: '서울특별시 성동구 가상로 12',
    address2: '1층 한빛카페',
    isDefault: true,
    pickupPlace: '문 앞',
    entrance: '공동현관 없음',
  }],
};
// 쇼핑몰별 기본 결제수단 (src/mall/config.js 의 defaultPayment 와 같게)
const MALLS = { saebyeok: 'TOSS_PAY', hanbaguni: 'KAKAO_PAY' };

if (!process.env.DATABASE_URL) {
  console.error('DATABASE_URL 이 없습니다. .env.local 에 넣거나 앞에 붙여 실행하세요.');
  process.exit(1);
}

const client = new pg.Client({ connectionString: process.env.DATABASE_URL });
await client.connect();
try {
  await client.query(await readFile(new URL('../db/schema.sql', import.meta.url), 'utf8'));
  for (const [mall, payment] of Object.entries(MALLS)) {
    const { rowCount } = await client.query(
      `INSERT INTO mall_member (mall, login_id, password_hash, name, phone, email, addresses, default_payment)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8) ON CONFLICT DO NOTHING`,
      [mall, SEED.loginId, hashPassword(SEED.password), SEED.name, SEED.phone, SEED.email, JSON.stringify(SEED.addresses), payment],
    );
    console.log(`${mall}: 시연 계정 ${rowCount ? '추가' : '이미 있음'}`);
  }
  console.log('표 준비 완료');
} finally {
  await client.end();
}
