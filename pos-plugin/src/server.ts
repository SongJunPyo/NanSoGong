import { posPluginSdk } from "@tossplace/pos-plugin-sdk";
import { API_BASE_URL, HTTP_TIMEOUT_MS, PLUGIN_KEY } from "./config";

// 난소공 백엔드 /api/pos-plugin/coupons/** (contracts/pos-plugin/README.md)

export type CartLine = { itemId: string; title: string; quantity: number; unitPrice: number };
export type Coupon = {
  couponId: number;
  code: string;
  name: string;
  discountAmount: number;
  itemId: string;
  itemTitle: string | null;
  discountTitle: string;
};

/** 서버가 거절한 요청 (4xx). message 는 직원에게 보여 줄 수 있는 문장 */
export class ServerError extends Error {
  constructor(readonly status: number, readonly code: string | undefined, message: string) {
    super(message);
  }
}

let merchantId: string | null = null;

/** 토스 가맹점 ID. 서버는 이것으로 연결된 매장을 찾는다 */
async function merchant(): Promise<string> {
  if (merchantId === null) {
    merchantId = String((await posPluginSdk.merchant.getMerchant()).id);
  }
  return merchantId;
}

async function post<T>(path: string, body: Record<string, unknown>): Promise<T> {
  // 객체를 그대로 넘긴다 (문자열로 넘기면 http.post 가 JSON 문자열로 한 번 더 감싼다. 서버는 둘 다 받는다)
  const res = await posPluginSdk.http.post(
    `${API_BASE_URL}/api/pos-plugin/coupons${path}`,
    { merchantId: await merchant(), ...body },
    // ngrok-skip-browser-warning: 실험 때 ngrok 무료 주소의 안내 화면을 건너뛴다 (실제 서버에는 영향 없음)
    [["Content-Type", "application/json"], ["X-Plugin-Key", PLUGIN_KEY], ["ngrok-skip-browser-warning", "1"]],
    { timeoutMs: HTTP_TIMEOUT_MS },
  );
  let parsed: unknown = null;
  try {
    parsed = res.body ? JSON.parse(res.body) : null;
  } catch {
    parsed = null;
  }
  if (res.code < 200 || res.code >= 300) {
    const error = (parsed ?? {}) as { code?: string; message?: string };
    throw new ServerError(res.code, error.code, error.message ?? `쿠폰 서버 오류 (${res.code})`);
  }
  return parsed as T;
}

/** 지금 장바구니에 쓸 수 있는 쿠폰 (할인 큰 순). 빈 장바구니로 부르면 쿠폰만 받아 간다 (POS 반영) */
export async function applicable(lines: CartLine[]): Promise<Coupon[]> {
  return (await post<{ coupons: Coupon[] }>("/applicable", { lines })).coupons;
}

/** 고른 쿠폰의 할인을 지금 장바구니로 확정 */
export function apply(couponId: number, lines: CartLine[]): Promise<Coupon> {
  return post<Coupon>("/apply", { couponId, lines });
}

/** 할인 주문을 만들었다 → 사용 기록. 같은 주문은 서버가 한 번만 남긴다 */
export function use(couponId: number, orderId: string, discountAmount: number, orderAmount: number): Promise<{ recorded: boolean }> {
  return post("/use", { couponId, orderId, discountAmount, orderAmount });
}
