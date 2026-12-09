// 서버 전용: DB 연결 (#482). 주소는 환경변수 DATABASE_URL 에만 둔다 (공개 저장소).
// Vercel 함수는 여러 번 데워지므로 연결 수를 작게 잡는다. 개발 서버의 다시 불러오기에도 연결이 쌓이지 않게 global 에 둔다.
import pg from 'pg';

const KEY = Symbol.for('demo-mall.pg-pool');

export function hasDatabase() {
  return Boolean(process.env.DATABASE_URL);
}

export function pool() {
  if (!globalThis[KEY]) {
    globalThis[KEY] = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 3, idleTimeoutMillis: 10_000 });
  }
  return globalThis[KEY];
}

export async function query(text, values) {
  return pool().query(text, values);
}

// 한 거래(transaction) 안에서 fn(client) 를 돌린다. 예외가 나면 되돌린다
export async function tx(fn) {
  const client = await pool().connect();
  try {
    await client.query('BEGIN');
    const result = await fn(client);
    await client.query('COMMIT');
    return result;
  } catch (error) {
    await client.query('ROLLBACK').catch(() => {});
    throw error;
  } finally {
    client.release();
  }
}
