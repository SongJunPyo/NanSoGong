// 토스 개발자센터에 올릴 zip 만들기: dist 폴더를 담는다 (토스 템플릿처럼 zip 안 경로가 dist/... 로 시작한다)
import { execFileSync } from "child_process";
import fs from "fs";
import path from "path";
import { fileURLToPath } from "url";

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), "..");
const out = path.join(root, "nansogong-pos-tab.zip");
for (const file of ["index.html", "iframe-manifest.json"]) {
  if (!fs.existsSync(path.join(root, "dist", file))) throw new Error(`dist/${file} 이 없습니다. npm run build 를 먼저 하세요`);
}
fs.rmSync(out, { force: true });
if (process.platform === "win32") {
  // PowerShell Compress-Archive 는 zip 안 경로를 역슬래시로 써서 개발자센터가 못 읽는다 → Windows 기본 tar 로 묶는다 (pos-plugin 과 같다)
  const tar = path.join(process.env.SystemRoot || "C:\\Windows", "System32", "tar.exe");
  execFileSync(tar, ["-a", "-cf", out, "dist"], { cwd: root, stdio: "inherit" });
} else {
  execFileSync("zip", ["-r", out, "dist", "-x", "*.DS_Store"], { cwd: root, stdio: "inherit" });
}
console.log(`[package] ${out}`);
