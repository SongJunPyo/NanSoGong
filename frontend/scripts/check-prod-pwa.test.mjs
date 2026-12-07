import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { join } from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { checkPwaAssets } from './check-prod-pwa.mjs'

const assetDir = fileURLToPath(new URL('../public/', import.meta.url))
const indexHtml = await readFile(join(assetDir, '..', 'index.html'), 'utf8')
const favicon = indexHtml.match(/<link\b[^>]*rel=["']icon["'][^>]*href=["']\/([^"']+)["']/i)[1]
const pageHtml = (faviconHref) => `<link rel="manifest" href="/manifest.webmanifest"><link rel="icon" href="/${faviconHref}"><link rel="apple-touch-icon" href="/apple-touch-icon.png"><meta name="theme-color" content="#0067ac">`
const manifest = JSON.stringify({
  theme_color: '#0067ac',
  display: 'standalone',
  icons: [
    { src: 'icon-192.png', sizes: '192x192', type: 'image/png' },
    { src: 'icon-512.png', sizes: '512x512', type: 'image/png' },
  ],
})

const baseUrl = 'https://nansogong.today'
const fetchFixture = (stale = false, faviconHref = favicon) => async (url) => {
  let body
  if (url.pathname === '/') body = pageHtml(faviconHref)
  else if (url.pathname === '/manifest.webmanifest') body = manifest
  else if (url.pathname.endsWith('.png')) {
    body = stale && url.pathname === '/icon-192.png' && !url.search ? 'stale icon' : await readFile(join(assetDir, url.pathname.slice(1)))
  } else return new Response(null, { status: 404 })
  return new Response(body)
}

test('새 자산이 일반 URL과 새 URL에서 모두 제공된다', async () => {
  assert.match(await checkPwaAssets(baseUrl, assetDir, fetchFixture()), /확인 완료/)
})

test('일반 URL에 오래된 아이콘이 남으면 실패한다', async () => {
  await assert.rejects(checkPwaAssets(baseUrl, assetDir, fetchFixture(true)), /캐시 확인 필요/)
})

test('운영 favicon 링크가 저장소 index.html 과 다르면 실패한다', async () => {
  const other = favicon === 'icon-192.png' ? 'icon-512.png' : 'icon-192.png'
  await assert.rejects(checkPwaAssets(baseUrl, assetDir, fetchFixture(false, other)), /favicon 링크가 저장소 index\.html/)
})
