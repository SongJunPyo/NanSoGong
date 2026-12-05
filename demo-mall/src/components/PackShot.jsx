import HanPackShot from '@/malls/hanbaguni/HanPackShot';
import { IS_HANBAGUNI } from '@/mall/config';

// 상품 사진 대신 쓰는 포장 일러스트. 종류(kind)별 모양 + 브랜드 색(tone).
// 실제 쇼핑몰 사진을 가져다 쓰지 않기 위해 직접 그린다.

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

function Label({ x, y, w, h, tone, brand, pack, volume, rx = 4, dark = false }) {
  const cx = x + w / 2;
  const packSize = fit(pack, w - 14, 24);
  return (
    <g>
      <rect x={x} y={y} width={w} height={h} rx={rx} fill={dark ? tone : '#ffffff'} />
      <text x={cx} y={y + h * 0.27} textAnchor="middle" fontSize={fit(brand, w - 16, 11)} fontWeight="700" fill={dark ? '#fff' : tone} letterSpacing="-0.2">
        {brand}
      </text>
      <text x={cx} y={y + h * 0.27 + packSize + 8} textAnchor="middle" fontSize={packSize} fontWeight="800" fill={dark ? '#fff' : '#262626'} letterSpacing="-0.6">
        {pack}
      </text>
      <text x={cx} y={y + h - 10} textAnchor="middle" fontSize="10.5" fontWeight="600" fill={dark ? 'rgba(255,255,255,.85)' : '#7a7a7a'}>
        {volume}
      </text>
    </g>
  );
}

function Strawberry({ x, y, s = 1, tone }) {
  return (
    <g transform={`translate(${x} ${y}) scale(${s})`}>
      <path d="M0 -13 C 12 -13 16 -4 12 6 C 8 14 3 18 0 20 C -3 18 -8 14 -12 6 C -16 -4 -12 -13 0 -13 Z" fill={tone} />
      <path d="M-9 -12 L-3 -15 L0 -20 L3 -15 L9 -12 L3 -10 L0 -13 L-3 -10 Z" fill="#3E8E41" />
      <circle cx="-4" cy="0" r="0.9" fill="#FCE9A8" />
      <circle cx="4" cy="3" r="0.9" fill="#FCE9A8" />
      <circle cx="0" cy="9" r="0.9" fill="#FCE9A8" />
    </g>
  );
}

const SHAPES = {
  carton: ({ tone, brand, pack, volume }) => (
    <g>
      <path d="M100 140 L190 140 L190 340 L100 340 Z" fill="#ffffff" />
      <path d="M190 140 L222 126 L222 326 L190 340 Z" fill={mix(tone, -0.18)} />
      <path d="M100 140 L145 104 L190 140 Z" fill="#F1F1F1" />
      <path d="M190 140 L145 104 L177 90 L222 126 Z" fill={mix(tone, -0.32)} />
      <path d="M143 104 L143 92 L177 78 L177 90 Z" fill="#E4E4E4" />
      <rect x="100" y="262" width="90" height="78" fill={tone} />
      <text x="145" y="176" textAnchor="middle" fontSize={fit(brand, 76, 11)} fontWeight="700" fill={tone}>{brand}</text>
      <text x="145" y={208 + fit(pack, 78, 24) / 3} textAnchor="middle" fontSize={fit(pack, 78, 24)} fontWeight="800" fill="#262626" letterSpacing="-0.6">{pack}</text>
      <text x="145" y="306" textAnchor="middle" fontSize="12" fontWeight="700" fill="#fff">{volume}</text>
    </g>
  ),
  bag: ({ tone, brand, pack, volume }) => (
    <g>
      <path d="M95 122 L205 122 L213 340 L87 340 Z" fill={tone} />
      <rect x="95" y="100" width="110" height="24" fill={mix(tone, -0.25)} />
      {[0, 1, 2, 3, 4, 5, 6, 7, 8, 9].map((i) => (
        <line key={i} x1={101 + i * 11} y1="102" x2={101 + i * 11} y2="122" stroke={mix(tone, -0.4)} strokeWidth="1" />
      ))}
      <circle cx="150" cy="148" r="6" fill={mix(tone, -0.3)} />
      <Label x={110} y={176} w={80} h={112} tone={tone} brand={brand} pack={pack} volume={volume} rx={6} />
    </g>
  ),
  punnet: ({ tone, brand, pack, volume }) => (
    <g>
      {[[110, 214], [134, 206], [160, 210], [186, 214], [122, 232], [148, 228], [174, 232], [198, 236], [104, 240]].map(([x, y], i) => (
        <Strawberry key={i} x={x} y={y} s={1.15} tone={tone} />
      ))}
      <path d="M80 236 L220 236 L208 332 L92 332 Z" fill="rgba(255,255,255,.55)" stroke="#D9D9D9" strokeWidth="1.5" />
      <path d="M76 226 L224 226 L220 238 L80 238 Z" fill="rgba(255,255,255,.7)" stroke="#D9D9D9" strokeWidth="1.5" />
      <rect x="98" y="262" width="104" height="52" rx="4" fill="#fff" stroke={mix(tone, 0.6)} />
      <text x="150" y="278" textAnchor="middle" fontSize={fit(brand, 90, 10.5)} fontWeight="700" fill={tone}>{brand}</text>
      <text x="150" y="298" textAnchor="middle" fontSize={fit(pack, 90, 17)} fontWeight="800" fill="#262626">{pack}</text>
      <text x="150" y="310" textAnchor="middle" fontSize="9" fontWeight="600" fill="#7a7a7a">{volume}</text>
    </g>
  ),
  jar: ({ tone, brand, pack, volume }) => (
    <g>
      <rect x="100" y="148" width="100" height="192" rx="20" fill={tone} />
      <rect x="110" y="160" width="8" height="168" rx="4" fill="#fff" opacity=".22" />
      <rect x="96" y="120" width="108" height="34" rx="6" fill={mix(tone, -0.35)} />
      <rect x="96" y="142" width="108" height="4" fill={mix(tone, -0.5)} opacity=".5" />
      <Label x={100} y={206} w={100} h={92} tone={tone} brand={brand} pack={pack} volume={volume} rx={0} />
    </g>
  ),
  bottle: ({ tone, brand, pack, volume }) => (
    <g>
      <rect x="126" y="70" width="48" height="28" rx="4" fill={mix(tone, -0.45)} />
      <path d="M130 96 L170 96 L170 128 C 170 148 200 150 200 176 L200 334 Q200 342 192 342 L108 342 Q100 342 100 334 L100 176 C 100 150 130 148 130 128 Z" fill={tone} />
      <rect x="110" y="168" width="8" height="160" rx="4" fill="#fff" opacity=".2" />
      <Label x={100} y={206} w={100} h={96} tone={tone} brand={brand} pack={pack} volume={volume} rx={0} />
    </g>
  ),
  block: ({ tone, brand, pack, volume }) => (
    <g>
      <path d="M66 244 L96 206 L240 206 L210 244 Z" fill={mix(tone, 0.82)} />
      <path d="M66 244 L96 206 L112 206 L82 244 Z" fill={mix(tone, 0.55)} />
      <path d="M66 244 L210 244 L210 330 L66 330 Z" fill={tone} />
      <path d="M210 244 L240 206 L240 292 L210 330 Z" fill={mix(tone, -0.28)} />
      <text x="138" y="270" textAnchor="middle" fontSize={fit(brand, 120, 11)} fontWeight="700" fill="rgba(255,255,255,.88)">{brand}</text>
      <text x="138" y={296 + fit(pack, 130, 24) / 4} textAnchor="middle" fontSize={fit(pack, 130, 24)} fontWeight="800" fill="#fff" letterSpacing="-0.6">{pack}</text>
      <text x="138" y="320" textAnchor="middle" fontSize="10.5" fontWeight="600" fill="rgba(255,255,255,.85)">{volume}</text>
    </g>
  ),
  tray: ({ tone, brand, pack, volume }) => (
    <g>
      {[0, 1, 2, 3, 4].map((i) => (
        <ellipse key={`b${i}`} cx={98 + i * 26} cy="246" rx="13" ry="16" fill="#EBD5B5" />
      ))}
      {[0, 1, 2, 3, 4].map((i) => (
        <ellipse key={`f${i}`} cx={111 + i * 26} cy="262" rx="13.5" ry="16.5" fill="#F2DEC2" />
      ))}
      <path d="M68 266 L232 266 L222 332 L78 332 Z" fill={mix(tone, 0.7)} />
      <path d="M68 266 L232 266 L230 276 L70 276 Z" fill={mix(tone, 0.5)} />
      <rect x="100" y="284" width="100" height="40" rx="4" fill="#fff" />
      <text x="150" y="298" textAnchor="middle" fontSize={fit(brand, 88, 10)} fontWeight="700" fill={tone}>{brand}</text>
      <text x="150" y="317" textAnchor="middle" fontSize={fit(`${pack} ${volume}`, 92, 15)} fontWeight="800" fill="#262626">{`${pack} ${volume}`}</text>
    </g>
  ),
  tub: ({ tone, brand, pack, volume }) => (
    <g>
      <path d="M92 196 L208 196 L200 330 Q150 344 100 330 Z" fill="#ffffff" />
      <path d="M96 300 L204 300 L200 330 Q150 344 100 330 Z" fill={mix(tone, 0.75)} />
      <rect x="88" y="176" width="124" height="22" rx="4" fill={mix(tone, -0.2)} />
      <ellipse cx="150" cy="176" rx="62" ry="15" fill={tone} />
      <text x="150" y="226" textAnchor="middle" fontSize={fit(brand, 96, 11)} fontWeight="700" fill={tone}>{brand}</text>
      <text x="150" y={258 + fit(pack, 100, 24) / 4} textAnchor="middle" fontSize={fit(pack, 100, 24)} fontWeight="800" fill="#262626" letterSpacing="-0.6">{pack}</text>
      <text x="150" y="320" textAnchor="middle" fontSize="10.5" fontWeight="600" fill="#5f5f5f">{volume}</text>
    </g>
  ),
  box: ({ tone, brand, pack, volume }) => (
    <g>
      <path d="M95 132 L125 112 L225 112 L195 132 Z" fill={mix(tone, 0.3)} />
      <path d="M95 132 L195 132 L195 340 L95 340 Z" fill={tone} />
      <path d="M195 132 L225 112 L225 320 L195 340 Z" fill={mix(tone, -0.28)} />
      <Label x={105} y={184} w={80} h={104} tone={tone} brand={brand} pack={pack} volume={volume} />
    </g>
  ),
  pouch: ({ tone, brand, pack, volume }) => (
    <g>
      <path d="M100 108 L200 108 L207 318 Q207 340 186 340 L114 340 Q93 340 93 318 Z" fill={tone} />
      <line x1="102" y1="128" x2="198" y2="128" stroke="#fff" strokeOpacity=".45" strokeWidth="2" strokeDasharray="4 3" />
      <path d="M100 108 L106 116 L100 124" fill="none" stroke={mix(tone, -0.35)} strokeWidth="1.5" />
      <Label x={110} y={170} w={80} h={104} tone={tone} brand={brand} pack={pack} volume={volume} rx={8} />
    </g>
  ),
};

// bare: 배경 없이 포장만 (배너처럼 색 배경 위에 올릴 때)
// 한바구니로 빌드하면 한바구니 전용 그림(정면 · 외곽선)을 쓴다
export default function PackShot({ product, className = '', soldOut = false, bare = false }) {
  if (IS_HANBAGUNI) return <HanPackShot product={product} className={className} soldOut={soldOut} bare={bare} />;
  const Shape = SHAPES[product.kind] ?? SHAPES.box;
  return (
    <svg
      viewBox="0 0 300 400"
      className={`block h-auto w-full ${className}`}
      role="img"
      aria-label={product.name}
    >
      {!bare && <rect width="300" height="400" fill="#F7F6F3" />}
      {!bare && <rect width="300" height="400" fill={product.tone} opacity="0.05" />}
      <ellipse cx="150" cy="346" rx="86" ry="9" fill="#000" opacity="0.07" />
      <Shape tone={product.tone} brand={product.brand} pack={product.pack} volume={product.volume} />
      {soldOut && (
        <g>
          <rect width="300" height="400" fill="#fff" opacity="0.55" />
          <rect x="105" y="180" width="90" height="40" rx="20" fill="#333" opacity="0.88" />
          <text x="150" y="206" textAnchor="middle" fontSize="17" fontWeight="700" fill="#fff">품절</text>
        </g>
      )}
    </svg>
  );
}
