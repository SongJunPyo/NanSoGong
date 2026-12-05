// 한바구니 상품 그림: 정면 · 굵은 외곽선 · 납작한 색 + 흰 배경.
// 새벽곳간(3/4 각도 입체 그림)과 일부러 다르게 그린다. 묶음 상품은 겹쳐 그리고 ×N 스티커를 붙인다.

const INK = '#2b2b2b';
const O = { stroke: INK, strokeWidth: 4, strokeLinejoin: 'round', strokeLinecap: 'round' };

function mix(hex, amount) {
  const n = parseInt(hex.slice(1), 16);
  const r = (n >> 16) & 255;
  const g = (n >> 8) & 255;
  const b = n & 255;
  const t = amount < 0 ? 0 : 255;
  const p = Math.abs(amount);
  const c = (v) => Math.round(v + (t - v) * p);
  return `rgb(${c(r)}, ${c(g)}, ${c(b)})`;
}

function fit(text, width, max) {
  return Math.min(max, Math.floor(width / Math.max(1, text.length) / 0.98));
}

function Label({ x, y, w, h, tone, brand, pack, volume, rx = 8 }) {
  const cx = x + w / 2;
  const size = fit(pack, w - 12, 22);
  return (
    <g>
      <rect x={x} y={y} width={w} height={h} rx={rx} fill="#fff" {...O} strokeWidth="3" />
      <text x={cx} y={y + 20} textAnchor="middle" fontSize={fit(brand, w - 14, 11)} fontWeight="800" fill={tone}>{brand}</text>
      <text x={cx} y={y + h / 2 + size / 3 + 2} textAnchor="middle" fontSize={size} fontWeight="900" fill={INK} letterSpacing="-0.5">{pack}</text>
      <text x={cx} y={y + h - 11} textAnchor="middle" fontSize="10" fontWeight="700" fill="#777">{volume}</text>
    </g>
  );
}

function Berry({ x, y, tone }) {
  return (
    <g transform={`translate(${x} ${y})`}>
      <path d="M0 -14 C 13 -14 17 -4 13 6 C 9 14 3 19 0 21 C -3 19 -9 14 -13 6 C -17 -4 -13 -14 0 -14 Z" fill={tone} {...O} strokeWidth="3" />
      <path d="M-8 -14 L0 -20 L8 -14 L0 -10 Z" fill="#4caf50" {...O} strokeWidth="2.5" />
    </g>
  );
}

const SHAPES = {
  carton: ({ tone, ...l }) => (
    <g>
      <rect x="128" y="80" width="44" height="18" rx="3" fill={mix(tone, 0.7)} {...O} />
      <path d="M104 136 L150 96 L196 136 Z" fill={mix(tone, 0.45)} {...O} />
      <rect x="104" y="136" width="92" height="200" rx="6" fill={tone} {...O} />
      <Label x={114} y={172} w={72} h={118} tone={tone} {...l} />
    </g>
  ),
  bag: ({ tone, ...l }) => (
    <g>
      <rect x="94" y="116" width="112" height="224" rx="16" fill={tone} {...O} />
      <rect x="94" y="100" width="112" height="28" rx="6" fill={mix(tone, -0.3)} {...O} />
      <path d="M100 114 l8 -6 l8 6 l8 -6 l8 6 l8 -6 l8 6 l8 -6 l8 6 l8 -6 l8 6 l8 -6 l8 6" fill="none" stroke="#fff" strokeWidth="2" opacity=".6" />
      <circle cx="150" cy="146" r="7" fill={mix(tone, 0.4)} {...O} strokeWidth="3" />
      <Label x={108} y={168} w={84} h={126} tone={tone} {...l} />
    </g>
  ),
  punnet: ({ tone, ...l }) => (
    <g>
      {[[104, 222], [128, 212], [154, 216], [180, 212], [200, 224], [116, 238], [142, 234], [168, 236], [192, 240]].map(([x, y], i) => (
        <Berry key={i} x={x} y={y} tone={tone} />
      ))}
      <path d="M78 240 L222 240 L208 334 L92 334 Z" fill="#fff" {...O} />
      <path d="M90 256 H210" stroke={INK} strokeWidth="2" opacity=".25" />
      <Label x={100} y={262} w={100} h={58} tone={tone} {...l} />
    </g>
  ),
  jar: ({ tone, ...l }) => (
    <g>
      <rect x="92" y="146" width="116" height="194" rx="28" fill={tone} {...O} />
      <rect x="100" y="114" width="100" height="36" rx="8" fill={mix(tone, -0.35)} {...O} />
      <Label x={102} y={196} w={96} h={98} tone={tone} {...l} />
    </g>
  ),
  bottle: ({ tone, ...l }) => (
    <g>
      <path d="M134 98 H166 V128 C166 146 200 150 200 176 V328 Q200 340 188 340 H112 Q100 340 100 328 V176 C100 150 134 146 134 128 Z" fill={tone} {...O} />
      <rect x="126" y="70" width="48" height="30" rx="6" fill={mix(tone, -0.45)} {...O} />
      <Label x={106} y={198} w={88} h={104} tone={tone} {...l} />
    </g>
  ),
  block: ({ tone, ...l }) => (
    <g>
      <rect x="58" y="212" width="184" height="124" rx="14" fill={tone} {...O} />
      <path d="M58 240 H242" stroke={INK} strokeWidth="3" opacity=".3" />
      <Label x={88} y={248} w={124} h={74} tone={tone} {...l} />
    </g>
  ),
  tray: ({ tone, ...l }) => (
    <g>
      {[86, 118, 150, 182, 214].map((x) => (
        <ellipse key={x} cx={x} cy="246" rx="15" ry="19" fill="#f3dec2" {...O} strokeWidth="3" />
      ))}
      <rect x="60" y="252" width="180" height="84" rx="14" fill={mix(tone, 0.55)} {...O} />
      <Label x={94} y={266} w={112} h={56} tone={tone} {...l} />
    </g>
  ),
  tub: ({ tone, ...l }) => (
    <g>
      <path d="M96 196 H204 L196 326 Q150 342 104 326 Z" fill="#fff" {...O} />
      <path d="M100 290 H200 L196 326 Q150 342 104 326 Z" fill={mix(tone, 0.6)} />
      <path d="M96 196 H204 L196 326 Q150 342 104 326 Z" fill="none" {...O} />
      <rect x="86" y="168" width="128" height="30" rx="10" fill={tone} {...O} />
      <text x="150" y="226" textAnchor="middle" fontSize={fit(l.brand, 90, 11)} fontWeight="800" fill={tone}>{l.brand}</text>
      <text x="150" y={258 + fit(l.pack, 96, 22) / 4} textAnchor="middle" fontSize={fit(l.pack, 96, 22)} fontWeight="900" fill={INK}>{l.pack}</text>
      <text x="150" y="316" textAnchor="middle" fontSize="10" fontWeight="700" fill="#555">{l.volume}</text>
    </g>
  ),
  box: ({ tone, ...l }) => (
    <g>
      <rect x="94" y="108" width="112" height="232" rx="8" fill={tone} {...O} />
      <path d="M94 136 H206" stroke={INK} strokeWidth="3" opacity=".35" />
      <Label x={104} y={170} w={92} h={120} tone={tone} {...l} />
    </g>
  ),
  pouch: ({ tone, ...l }) => (
    <g>
      <path d="M98 110 H202 L208 322 Q208 340 190 340 H110 Q92 340 92 322 Z" fill={tone} {...O} />
      <path d="M100 130 H200" stroke="#fff" strokeWidth="3" strokeDasharray="6 5" opacity=".7" />
      <Label x={108} y={168} w={84} h={124} tone={tone} rx={12} {...l} />
    </g>
  ),
};

// "1L X 12개" → 12, "30구 X 3판" → 3. 묶음이 아니면 1
function bundleCount(volume) {
  const m = /X\s*(\d+)/i.exec(volume ?? '');
  return m ? Number(m[1]) : 1;
}

export default function HanPackShot({ product, className = '', soldOut = false, bare = false }) {
  const Shape = SHAPES[product.kind] ?? SHAPES.box;
  const count = bundleCount(product.volume);
  const props = { tone: product.tone, brand: product.brand, pack: product.pack, volume: product.volume };
  return (
    <svg viewBox="0 0 300 400" className={`block h-auto w-full ${className}`} role="img" aria-label={product.name}>
      {!bare && <rect width="300" height="400" fill="#ffffff" />}
      {!bare && <circle cx="150" cy="228" r="122" fill={product.tone} opacity="0.09" />}
      {count > 1 && (
        <g opacity="0.45" transform="translate(26 -12)">
          <Shape {...props} />
        </g>
      )}
      <Shape {...props} />
      {count > 1 && (
        <g>
          <circle cx="232" cy="96" r="30" fill={INK} />
          <text x="232" y="104" textAnchor="middle" fontSize={count >= 10 ? 21 : 24} fontWeight="900" fill="#fff">×{count}</text>
        </g>
      )}
      {soldOut && (
        <g>
          <rect width="300" height="400" fill="#fff" opacity="0.6" />
          <rect x="100" y="180" width="100" height="40" rx="8" fill={INK} />
          <text x="150" y="206" textAnchor="middle" fontSize="17" fontWeight="800" fill="#fff">일시품절</text>
        </g>
      )}
    </svg>
  );
}
