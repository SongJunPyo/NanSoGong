// 토스 개발자센터에 올릴 zip 만들기: dist/main.js 하나를 담는다 (POS 시험 때 올린 zip 과 같은 모양)
const { execFileSync } = require("child_process");
const fs = require("fs");
const path = require("path");

const root = path.join(__dirname, "..");
const out = path.join(root, "nansogong-pos-plugin.zip");
if (!fs.existsSync(path.join(root, "dist", "main.js"))) throw new Error("dist/main.js 가 없습니다. npm run build 를 먼저 하세요");
fs.rmSync(out, { force: true });
if (process.platform === "win32") {
  // PowerShell Compress-Archive 는 zip 안 경로를 dist\main.js(역슬래시)로 써서 개발자센터가 main.js 를 못 찾는다 → Windows 기본 tar 로 묶는다
  const tar = path.join(process.env.SystemRoot || "C:\\Windows", "System32", "tar.exe");
  execFileSync(tar, ["-a", "-cf", out, "dist/main.js"], { cwd: root, stdio: "inherit" });
} else {
  execFileSync("zip", ["-r", out, "dist/main.js"], { cwd: root, stdio: "inherit" });
}
console.log(`[package] ${out}`);
