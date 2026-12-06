export function won(n) {
  return `${Number(n || 0).toLocaleString('ko-KR')}원`;
}

export function num(n) {
  return Number(n || 0).toLocaleString('ko-KR');
}

export function formatDateTime(iso) {
  const d = new Date(iso);
  const p = (v) => String(v).padStart(2, '0');
  return `${d.getFullYear()}.${p(d.getMonth() + 1)}.${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

export function maskName(name) {
  if (!name) return '';
  return name[0] + '*'.repeat(Math.max(1, name.length - 1));
}
