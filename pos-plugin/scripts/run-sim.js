// Windows 용 시뮬레이터 실행기.
// 토스 PluginTester 는 개발 서버를 띄울 때 lsof · kill · spawn('pnpm') 을 써서 Windows 에서 멈춘다.
// 그래서 개발 서버(:3030)는 여기서 직접 띄우고, PluginTester 의 개발 서버 띄우기만 건너뛴다.
const { spawn } = require("child_process");
const path = require("path");
const { PluginTester } = require("@tossplace/pos-plugin-test");

const root = path.join(__dirname, "..");

function startDevServer() {
  return new Promise((resolve, reject) => {
    const child = spawn("npm", ["run", "dev"], { cwd: root, shell: true });
    let out = "";
    const onData = (d) => {
      const s = d.toString();
      process.stdout.write(s);
      out += s;
      if (/compiled|successfully/.test(out)) resolve(child);
    };
    child.stdout.on("data", onData);
    child.stderr.on("data", onData);
    child.on("error", reject);
    child.on("exit", (code) => reject(new Error(`개발 서버 종료 (code ${code})`)));
  });
}

(async () => {
  const dev = await startDevServer();
  const stop = () => {
    // shell 로 띄운 npm 하위 프로세스까지 정리
    if (process.platform === "win32") spawn("taskkill", ["/pid", String(dev.pid), "/T", "/F"]);
    else dev.kill();
    process.exit(0);
  };
  process.on("SIGINT", stop);
  process.on("SIGTERM", stop);

  const tester = new PluginTester();
  tester.startDevServer = async () => {};
  await tester.start(() => {});
  console.log("[run-sim] 시뮬레이터 창이 열렸습니다. 장바구니에 메뉴를 담으면 쓸 수 있는 쿠폰 알림이 나옵니다.");
})().catch((e) => {
  console.error("[run-sim] 실패:", e);
  process.exit(1);
});
