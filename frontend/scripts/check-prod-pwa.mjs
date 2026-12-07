import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const DEFAULT_URL = 'https://nansogong.today'
const ASSET_DIR = fileURLToPath(new URL('../public/', import.meta.url))
const ICONS = [
  ['icon-192.png', '192x192'],
  ['icon-512.png', '512x512'],
  ['apple-touch-icon.png', null],
]

function digest(bytes) {
  return createHash('sha256').update(bytes).digest('hex')
}

async function getBytes(baseUrl, path, fetchImpl, fresh = false) {
  const url = new URL(path, baseUrl)
  if (fresh) url.searchParams.set('pwa-check', Date.now().toString())
  const response = await fetchImpl(url, { signal: AbortSignal.timeout(15000) })
  if (!response.ok) throw new Error(`${url.pathname}: HTTP ${response.status}`)
  return Buffer.from(await response.arrayBuffer())
}

// 저장소 index.html 의 favicon 경로를 기준으로 삼는다 (아이콘 파일이 바뀌어도 이 스크립트를 고치지 않게)
async function expectedFavicon(assetDir) {
  const source = await readFile(join(assetDir, '..', 'index.html'), 'utf8')
  const href = source.match(/<link\b[^>]*rel=["']icon["'][^>]*href=["']\/([^"']+)["']/i)?.[1]
  if (!href) throw new Error('저장소 index.html: favicon 링크를 찾지 못했습니다')
  return href
}

function escapeRegExp(text) {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

async function checkResource(baseUrl, path, fetchImpl) {
  const normal = await getBytes(baseUrl, path, fetchImpl)
  const fresh = await getBytes(baseUrl, path, fetchImpl, true)
  if (!normal.equals(fresh)) throw new Error(`${path}: 일반 URL과 새 URL의 응답이 다릅니다 (캐시 확인 필요)`)
  return normal
}

export async function checkPwaAssets(baseUrl = DEFAULT_URL, assetDir = ASSET_DIR, fetchImpl = fetch) {
  const html = (await checkResource(baseUrl, '/', fetchImpl)).toString('utf8')
  if (!/<link\b[^>]*rel=["']manifest["'][^>]*>/i.test(html)) throw new Error('HTML: 매니페스트 링크가 없습니다')
  const favicon = await expectedFavicon(assetDir)
  if (!new RegExp(`<link\\b[^>]*rel=["']icon["'][^>]*href=["']/${escapeRegExp(favicon)}["']`, 'i').test(html)) {
    throw new Error(`HTML: favicon 링크가 저장소 index.html 의 /${favicon} 과 다릅니다`)
  }
  if (!/<link\b[^>]*rel=["']apple-touch-icon["'][^>]*href=["']\/apple-touch-icon\.png["']/i.test(html)) {
    throw new Error('HTML: Apple 터치 아이콘 링크가 없습니다')
  }
  if (!html.includes('content="#0067ac"')) throw new Error('HTML: 새 테마 색상이 없습니다')

  const manifest = JSON.parse((await checkResource(baseUrl, '/manifest.webmanifest', fetchImpl)).toString('utf8'))
  if (manifest.theme_color !== '#0067ac' || manifest.display !== 'standalone') {
    throw new Error('매니페스트: 새 PWA 설정이 아닙니다')
  }

  const icons = ICONS.some(([name]) => name === favicon) ? ICONS : [...ICONS, [favicon, null]]
  for (const [name, size] of icons) {
    if (size && !manifest.icons?.some((icon) => icon.src === name && icon.sizes === size && icon.type === 'image/png')) {
      throw new Error(`매니페스트: ${name} 항목이 없습니다`)
    }
    const actual = await checkResource(baseUrl, `/${name}`, fetchImpl)
    const expected = await readFile(join(assetDir, name))
    if (!actual.equals(expected)) throw new Error(`${name}: 저장소 frontend/public 의 파일과 다릅니다`)
  }

  return `HTML, 매니페스트, 아이콘 ${icons.length}개 확인 완료 (${digest(Buffer.from(html)).slice(0, 12)})`
}

if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  checkPwaAssets(process.argv[2]).then(
    (message) => console.log(message),
    (error) => { console.error(error.message); process.exitCode = 1 },
  )
}
