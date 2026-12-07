// POS 탭 화면: 난소공 웹앱을 탭 안에 그대로 띄운다. 쿠폰 적용은 워커 플러그인(pos-plugin/)이 따로 한다
// 빌드할 때 vite.config.ts 가 .env 값으로 바꿔 넣는다
declare const __NSG_WEB_URL__: string;
export {}; // 모듈로 만들어 전역 이름(window.status 등)과 겹치지 않게 한다

/** 이 시간 안에 웹앱이 뜨지 않으면 다시 열기 버튼을 보여 준다 (ms) */
const LOAD_TIMEOUT_MS = 20000;

const frame = document.getElementById("app") as HTMLIFrameElement;
const overlay = document.getElementById("status") as HTMLDivElement;
const message = document.getElementById("message") as HTMLParagraphElement;
const retry = document.getElementById("retry") as HTMLButtonElement;

let timer: number | undefined;

function open() {
  overlay.hidden = false;
  retry.hidden = true;
  message.textContent = "난소공을 여는 중이에요";
  window.clearTimeout(timer);
  timer = window.setTimeout(() => {
    message.textContent = "난소공이 열리지 않아요. 인터넷 연결을 확인하고 다시 열어 주세요";
    retry.hidden = false;
  }, LOAD_TIMEOUT_MS);
  frame.src = __NSG_WEB_URL__; // 같은 주소를 다시 넣어도 새로 불러온다
}

/** 웹앱 출처. 이 출처에서 온 준비 신호만 믿는다 */
const WEB_ORIGIN = new URL(__NSG_WEB_URL__).origin;

// iframe 의 load 는 불러오기에 실패해 브라우저 오류 화면이 떠도 나므로 쓰지 않는다.
// 웹앱(frontend/src/main.jsx)이 뜬 뒤 보내는 준비 신호를 받았을 때만 안내 화면을 숨긴다
window.addEventListener("message", (event) => {
  if (event.origin !== WEB_ORIGIN || event.source !== frame.contentWindow) return;
  if (event.data?.type !== "nsg-ready") return;
  window.clearTimeout(timer);
  overlay.hidden = true;
});
retry.addEventListener("click", open);

open();
