import { useEffect, useState } from 'react'
import { useLocation, useNavigate, useParams } from 'react-router-dom'
import { ChevronDown } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Field, H1, HeadRow, Label, P, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { toast } from '@/components/ui/toast'
import { ButtonLoading } from '@/components/ui/loading'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { won } from '@/lib/format'
import { useIsDesktop } from '@/hooks/useViewport'
import { useMallConnections } from '@/features/integration/mallConnectQueries'
import {
  useCreateSupplier, useDeleteSupplier, useInventoryItem, usePurchaseSetting, useSaveInventoryItem, useSuppliers, useUpdateSupplier,
} from '@/features/inventory/queries'
import { ITEM_CATEGORIES, ITEM_UNITS, PACK_LABELS, UNIT_LABEL } from '@/features/inventory/display'
import {
  formatPhoneInput, isPhone, isWebUrl, leadTimeProblem, mallPickFrom, mallSearchUrl, nextPurchaseConfig, packFillFrom, parseLeadTime, shopNameFromUrl, supplierKind,
  withRo,
} from '@/features/inventory/orderMethod'

const ITEM_NAME_ERROR_ID = 'item-name-error'
const UNIT_ERROR_ID = 'item-unit-error'
const PACK_ERROR_ID = 'pack-size-error'
const PRICE_ERROR_ID = 'pack-price-error'
const PRODUCT_URL_ERROR_ID = 'product-url-error'
const SHEET_ERROR_ID = 'supplier-sheet-error'
const LEAD_TIME_ERROR_ID = 'lead-time-error'

const inputCls =
  'h-[52px] w-full min-w-0 rounded-input bg-surface-muted px-4 text-body font-medium text-ink outline-none placeholder:font-normal placeholder:text-ink-mute focus:ring-2 focus:ring-woori-blue'
// 숫자 칸 입력 정리 — 숫자와 소수점 하나만 남긴다. 소수점을 몰래 지우지 않는다 (0.5 → 5 가 되지 않게)
//   정수만 받는 칸은 화면이 검사해서 오류를 보여 준다 (isWhole)
const cleanNumber = (v) => {
  const [head, ...rest] = String(v).replace(/[^\d.]/g, '').split('.')
  return rest.length ? `${head}.${rest.join('')}` : head
}
const isWhole = (v) => /^\d+$/.test(v)
const isDecimal = (v) => /^\d+(\.\d{1,3})?$/.test(v) // 관리 단위 수량은 소수 셋째 자리까지 (DECIMAL(19,3))
// 보여 줄 때만 정수 부분에 쉼표 (입력 중인 '0.' 도 그대로 보인다)
const showNumber = (v) => {
  if (v === '') return ''
  const [head, tail] = String(v).split('.')
  return `${head === '' ? '' : won(Number(head))}${tail !== undefined ? `.${tail}` : ''}`
}
// 서버 숫자(1000.000) → 입력 칸 글자('1000')
const numberText = (v) => (v === null || v === undefined ? '' : String(Number(v)))
// 고르는 칸에 서버의 다른 값도 보이게 (데모의 '판' · '통' · '커피' 등)
const withCurrent = (options, current) => (current && !options.includes(current) ? [...options, current] : options)

// "쇼핑몰에서 찾아보기"로 쇼핑몰에 다녀오는 동안 입력 중인 값을 이 탭(sessionStorage)에 잠시 둔다.
//   돌아오는 주소는 …/edit?mallPick=1 (+ 쇼핑몰이 붙인 상품 칸). 1시간이 지난 값 · 다른 품목의 값은 쓰지 않는다
const DRAFT_KEY = 'nansogong:item-edit-draft'
const DRAFT_TTL_MS = 60 * 60 * 1000
function saveDraft(draft) {
  try {
    sessionStorage.setItem(DRAFT_KEY, JSON.stringify({ ...draft, at: Date.now() }))
  } catch {
    // 저장소를 막은 브라우저: 돌아오면 저장된 값부터 다시 보인다
  }
}
function readDraft(itemKey) {
  try {
    const draft = JSON.parse(sessionStorage.getItem(DRAFT_KEY) ?? 'null')
    return draft?.itemKey === itemKey && Date.now() - draft.at < DRAFT_TTL_MS ? draft : null
  } catch {
    return null
  }
}
function clearDraft() {
  try {
    sessionStorage.removeItem(DRAFT_KEY)
  } catch {
    // 저장소를 막은 브라우저
  }
}

/** 고르는 칸 — 기본 select 에 Field 와 같은 모양을 입힌다 */
function SelectField({ label, value, onChange, options, disabled }) {
  return (
    <label className="flex flex-col gap-2">
      <Label>{label}</Label>
      <span className="relative">
        <select
          value={value}
          onChange={(e) => onChange(e.target.value)}
          disabled={disabled}
          className={`${inputCls} appearance-none pr-10 disabled:text-ink-sub`}
        >
          {options.map((o) => (
            <option key={o.value} value={o.value}>
              {o.label}
            </option>
          ))}
        </select>
        {!disabled && (
          <ChevronDown size={18} aria-hidden="true" className="pointer-events-none absolute top-1/2 right-4 -translate-y-1/2 text-ink-sub" />
        )}
      </span>
    </label>
  )
}

/** 숫자 칸 — 쉼표를 붙여 보여 주고 오른쪽에 단위를 둔다 */
function NumberField({ label, value, onChange, suffix, placeholder, id, invalid, errorId }) {
  return (
    <label className="flex flex-col gap-2">
      {label && <Label>{label}</Label>}
      <span className="relative">
        <input
          id={id}
          inputMode="decimal"
          value={showNumber(value)}
          onChange={(e) => onChange(cleanNumber(e.target.value))}
          placeholder={placeholder}
          aria-invalid={invalid || undefined}
          aria-describedby={invalid && errorId ? errorId : undefined}
          className={`${inputCls} pr-12 ${invalid ? 'ring-[1.5px] ring-danger' : ''}`}
        />
        <span className="pointer-events-none absolute top-1/2 right-4 -translate-y-1/2 text-body text-ink-sub">{suffix}</span>
      </span>
    </label>
  )
}

/** 글자 칸 — 오류 표시 · 설명 연결이 되는 입력 */
function TextField({ label, value, onChange, placeholder, maxLength, inputMode, invalid, errorId, autoFocus }) {
  return (
    <label className="flex flex-col gap-2">
      <Label>{label}</Label>
      <input
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={placeholder}
        maxLength={maxLength}
        inputMode={inputMode}
        autoFocus={autoFocus}
        aria-invalid={invalid || undefined}
        aria-describedby={invalid && errorId ? errorId : undefined}
        className={`${inputCls} ${invalid ? 'ring-[1.5px] ring-danger' : ''}`}
      />
    </label>
  )
}

/** 하나만 고르는 칩 (다시 누르면 선택 해제) */
function ChoiceChips({ label, items, value, onChange }) {
  return (
    <div role="radiogroup" aria-label={label} className="flex flex-wrap gap-2">
      {items.map((item) => {
        const on = item.value === value
        return (
          <button
            key={item.value}
            type="button"
            role="radio"
            aria-checked={on}
            onClick={() => onChange(on ? null : item.value)}
            className={`rounded-chip px-3.5 py-2 text-center text-[13px] ${on ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted font-medium text-ink-sub'}`}
          >
            {item.label}
          </button>
        )
      })}
    </div>
  )
}

/**
 * 21-1 품목 등록 · 수정 (UF-09) — 품목은 품목 API (#178), 공급처는 품목 구매 설정 API (#189)
 *   주요 거래처는 "어디서 사나요?" 하나만: 오프라인 거래처(전화번호) 또는 온라인 상품 페이지 주소
 *   (domain.md "거래처 · 품목 구매 설정" 10). 입고분(소비기한) 편집은 없앴다 (#178 정할 것 4)
 */
export default function ItemEditPage() {
  const { id } = useParams()
  const itemId = /^\d+$/.test(id ?? '') ? Number(id) : null // 'new' 면 새 품목
  const item = useInventoryItem(itemId)
  const setting = usePurchaseSetting(itemId)
  const title = itemId ? '품목 수정' : '품목 추가'

  const error = itemId ? (item.error ?? setting.error) : null
  if (error) {
    return (
      <Screen title={title}>
        <p role="status" className="py-10 text-center text-label text-ink-sub">{error.message}</p>
      </Screen>
    )
  }
  if (itemId && (item.isPending || setting.isPending)) {
    return (
      <Screen title={title}>
        <p role="status" className="py-10 text-center text-label text-ink-sub">품목을 불러오는 중이에요</p>
      </Screen>
    )
  }
  return <ItemForm key={itemId ?? 'new'} title={title} item={itemId ? item.data : null} setting={itemId ? setting.data : null} />
}

/**
 * 다른 화면의 팝업에서 새 품목만 등록한다 (메뉴 레시피의 [재고 품목으로 등록]). 품목 등록 화면과 같은 입력 · 검사 · 저장을 쓴다.
 *   name · unit: 미리 채울 품목명 · 관리 단위. unit 이 없으면(null) '개'로 시작하고, G · ML · EA 가 아닌 값('' 포함)이면
 *     고르지 않은 채로 시작해 사장님이 고르게 한다 (관리 단위는 저장 뒤 못 바꾼다)
 *   onSaved(item): 품목이 저장되면 부른다. 주요 거래처만 실패해도 부른다 — 품목은 이미 생겼으니 연결하고, 거래처는 품목 수정에서 다시 정한다.
 *     화면은 옮기지 않는다 (초기 재고 입력은 재고 화면에서)
 *   onBusyChange(저장 중인지): 저장 중에 팝업을 닫지 않게 알린다 (닫히면 저장 결과를 받지 못해 품목이 연결되지 않는다)
 *   앱 밖으로 나가는 "쇼핑몰에서 찾아보기"는 쓰지 않는다 — 다녀오면 팝업을 연 화면의 입력이 사라진다
 */
export function ItemCreateForm({ name, unit, onSaved, onBusyChange }) {
  return <ItemForm item={null} setting={null} embedded={{ name, unit, onSaved, onBusyChange }} />
}

// 팝업 안: 화면 머리 · 제목 없이 칸만 쌓는다
const EmbeddedFrame = ({ children }) => <div className="flex flex-col gap-5 pb-2">{children}</div>

function ItemForm({ title, item, setting, embedded = null }) {
  const navigate = useNavigate()
  const location = useLocation()
  const save = useSaveInventoryItem()
  // 새 품목인데 품목만 저장되고 공급처가 실패하면, 다시 누를 때 품목을 또 만들지 않고 이 번호를 고친다
  const [savedId, setSavedId] = useState(item?.id ?? null)
  // 관리 단위는 품목 번호를 받은 뒤에는 바꿀 수 없다 (수정 요청에 unit 이 없다).
  //   새 품목이 저장되고 공급처만 실패한 경우에도 잠근다 — 안 그러면 화면만 바뀌고 서버에는 처음 단위가 남는다
  const unitLocked = savedId != null

  // 쇼핑몰에서 돌아왔으면(…?mallPick=1) 떠나기 전에 입력하던 값으로 시작한다. 주소의 쿼리는 처음 한 번만 읽고 지운다
  const [returned] = useState(() => {
    if (embedded || !new URLSearchParams(location.search).has('mallPick')) return null
    return { search: location.search, draft: readDraft(String(item?.id ?? 'new')) }
  })
  useEffect(() => {
    if (!returned) return
    clearDraft()
    navigate(location.pathname, { replace: true })
  }, [returned]) // eslint-disable-line react-hooks/exhaustive-deps -- 처음 한 번만
  const draft = returned?.draft ?? null

  const [itemName, setItemName] = useState(draft?.itemName ?? item?.name ?? embedded?.name ?? '')
  const [category, setCategory] = useState(draft?.category ?? item?.category ?? '기타')
  const [unit, setUnit] = useState(draft?.unit ?? item?.unit ?? (embedded?.unit == null ? 'EA' : UNIT_LABEL[embedded.unit] ? embedded.unit : ''))
  const [packLabel, setPackLabel] = useState(draft?.packLabel ?? item?.purchaseUnit ?? '개')
  // 새 품목은 빈칸으로 시작한다. 1을 미리 넣으면 단위를 ml · 팩으로 바꿨을 때 '1팩 = 1ml' 로 저장되기 쉽다 (#567)
  const [packSize, setPackSize] = useState(draft?.packSize ?? (item?.packSize != null ? numberText(item.packSize) : ''))
  const [packPrice, setPackPrice] = useState(draft?.packPrice ?? numberText(item?.packPrice))
  const [triedSave, setTriedSave] = useState(false)
  const supplier = useSupplierChoice(setting, returned)
  // 팝업에서 쓸 때: 저장 중인지 팝업을 연 화면에 알린다 (저장 중에는 팝업을 닫지 않게)
  const onBusyChange = embedded?.onBusyChange
  useEffect(() => { onBusyChange?.(save.isPending) }, [onBusyChange, save.isPending])

  // 포장 규격 · 구매 단가는 오프라인이거나 온라인 상품이 정해졌을 때만 묻는다 (온라인은 고른 상품마다 달라서)
  const showPack = supplier.tab === 'offline' || supplier.hasOnlineProduct
  // 쇼핑몰에서 상품을 새로 고르면 그 상품의 용량 · 포장 · 판매가로 한 번 채운다. 그 뒤에는 사장님이 고친 값을 그대로 둔다
  const pickKey = supplier.picked ? `${supplier.picked.mallKey}:${supplier.picked.productRef}:${supplier.picked.optionId ?? ''}` : null
  const [filled, setFilled] = useState({ key: null, mismatch: false })
  if (pickKey && pickKey !== filled.key) {
    const fill = packFillFrom(supplier.picked.pack, { unit, unitLocked })
    if (fill.unit) setUnit(fill.unit)
    if (fill.packSize) setPackSize(fill.packSize)
    if (fill.packLabel) setPackLabel(fill.packLabel)
    if (fill.packPrice !== undefined) setPackPrice(fill.packPrice)
    setFilled({ key: pickKey, mismatch: Boolean(fill.mismatch) })
  }
  const filledFromPick = pickKey != null && filled.key === pickKey

  // 쇼핑몰 검색 화면으로 간다: 입력 중인 값을 두고, 품목명으로 찾는다. 새 품목은 아직 번호가 없어 new 로 돌아온다
  const findInMall = (mall) => {
    const itemKey = String(savedId ?? 'new')
    const back = `${window.location.origin}/inventory/items/${itemKey}/edit?mallPick=1`
    const url = mallSearchUrl(mall.baseUrl, itemName, back)
    if (!url) return
    saveDraft({ itemKey, itemName, category, unit, packLabel, packSize, packPrice, leadTimeEdits: supplier.leadTimeEdits })
    window.location.assign(url)
  }

  const itemNameError = triedSave && !itemName.trim() ? '품목명을 입력해 주세요' : ''
  const unitError = triedSave && !unit ? '관리 단위를 골라 주세요. 등록한 뒤에는 바꿀 수 없어요' : ''
  const unitLabel = UNIT_LABEL[unit] ?? ''
  // 낱개로 사서 낱개로 쓰는 품목(1개 = 1개)만 빈칸을 1로 본다
  const singlePiece = unit === 'EA' && packLabel === '개'
  const sizeText = packSize === '' && singlePiece ? '1' : packSize
  const size = isDecimal(sizeText) ? Number(sizeText) : 0
  // 포장 규격은 0보다 큰 수 — 잘못된 값을 1 같은 기본값으로 바꿔 저장하지 않는다 (낱개 품목의 빈칸만 예외)
  const packSizeError = sizeText === '' ? '포장 규격을 입력해 주세요' : !isDecimal(sizeText) || size <= 0 ? '0보다 큰 수로 입력해 주세요 (소수는 셋째 자리까지)' : ''
  const packPriceError = packPrice !== '' && !isWhole(packPrice) ? '구매 단가는 원 단위 정수로 입력해 주세요' : ''
  // 관리 단위 1당 단가 (item.unit_cost, 소수 넷째 자리까지) — 저장은 서버가 계산한다
  const unitCost = size > 0 && packPrice !== '' ? Math.round((Number(packPrice) / size) * 10000) / 10000 : null
  // 종류는 화면에 따로 묻지 않는다: 새 품목은 분류로 정하고, 수정은 분류를 바꿀 때만 다시 정한다
  const itemType = item && category === item.category ? item.itemType : category === '포장재' ? 'PACKAGING' : 'INGREDIENT'

  const saveItem = () => {
    setTriedSave(true)
    if (!itemName.trim() || !unit || supplier.missing || (showPack && (packSizeError || packPriceError)) || supplier.productUrlError || supplier.leadTimeError) return
    const itemBody = {
      name: itemName.trim(),
      itemType,
      category,
      purchaseUnit: packLabel,
      // 묻지 않은 경우(온라인 상품을 아직 안 고름)는 저장된 값을 그대로 둔다
      ...(showPack
        ? { packSize: size, packPrice: packPrice === '' ? null : Number(packPrice) }
        : { packSize: item?.packSize ?? 1, packPrice: item?.packPrice ?? null }),
      ...(savedId ? {} : { unit }), // 관리 단위는 등록 때만 (수정 요청에는 없다)
    }
    save.mutate(
      { itemId: savedId, itemBody, ...supplier.toSave({ isNew: !item }) },
      {
        onSuccess: ({ item: saved, supplierError }) => {
          setSavedId(saved.id)
          if (supplierError) {
            toast(`품목은 저장했지만 공급처는 저장하지 못했어요 · ${supplierError.message}`, { tone: 'error' })
            // 팝업: 품목은 이미 생겼으니 연결한다. 닫은 뒤 다시 등록하면 같은 품목이 또 생긴다 (거래처는 품목 수정에서 다시 정한다)
            if (embedded) embedded.onSaved?.(saved)
            return
          }
          toast(item ? '품목 정보를 저장했어요' : '품목을 추가했어요')
          if (embedded) {
            embedded.onSaved?.(saved)
            return
          }
          // 수정은 온 곳(품목 상세)으로 돌아가고, 새 품목은 바로 초기 재고 입력으로 이어 간다 (UF-09 2 → 3)
          //   쇼핑몰에 다녀왔으면 바로 앞 기록이 쇼핑몰 화면이라 뒤로 가지 않고 품목 상세로 바꾼다
          if (item && location.key !== 'default' && !returned) navigate(-1)
          else if (item) navigate(`/inventory/items/${saved.id}`, { replace: true })
          else navigate(`/inventory/items/${saved.id}/initial-stock`, { replace: true })
        },
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )
  }

  // 관리 단위를 '개' 로 바꾸면 구매 단위도 1개 = 1개 로 맞춘다 (빈칸 = 1, 앞서 넣은 ml · g 수를 남기지 않는다)
  const changeUnit = (next) => {
    setUnit(next)
    if (next === 'EA' && packLabel === '개') setPackSize('')
  }

  const pair = (a, b) => (
    <div className="grid grid-cols-2 gap-2.5">
      {a}
      {b}
    </div>
  )

  const Frame = embedded ? EmbeddedFrame : Screen
  return (
    <Frame title={title}>
      {/* 제목은 입력 중인 품목명을 그대로 따라간다 (팝업은 팝업 제목이 있다) */}
      {!embedded && <H1>{itemName.trim() || '새 품목'}</H1>}

      <div className="flex flex-col">
        <Field
          label="품목명"
          value={itemName}
          onChange={(e) => setItemName(e.target.value)}
          placeholder="예: 우유 1L"
          maxLength={100}
          highlight={!!itemNameError}
        />
        <InlineError id={ITEM_NAME_ERROR_ID}>{itemNameError}</InlineError>
      </div>
      {pair(
        <SelectField
          label="분류"
          value={category}
          onChange={setCategory}
          options={withCurrent(ITEM_CATEGORIES, item?.category).map((c) => ({ value: c, label: c }))}
        />,
        // 관리 단위는 재고 · 레시피 수량의 기준이라 등록 뒤에는 바꿀 수 없다 (서버 수정 요청에 없음)
        //   팝업에서 재료 단위를 몰라 비워 둔 채 시작했으면 '단위 선택'을 두고 고르게 한다
        <SelectField label={unitLocked ? '관리 단위 (바꿀 수 없어요)' : '관리 단위'} value={unit} onChange={changeUnit} options={unit === '' ? [{ value: '', label: '단위 선택' }, ...ITEM_UNITS] : ITEM_UNITS} disabled={unitLocked} />,
      )}
      <InlineError id={UNIT_ERROR_ID}>{unitError}</InlineError>

      <SupplierCard choice={supplier} showErrors={triedSave} itemName={itemName} onFindInMall={embedded ? null : findInMall} />

      {showPack && (
        <>
          {/* 포장 규격(pack_size) — 주문은 구매 단위(병 · 봉)로, 재고 · 레시피는 관리 단위(ml · g)로 세서 둘을 잇는다
              '포장 규격'이라는 말만으로는 왜 필요한지 몰라서, 제목은 질문으로 · 아래에 쓰임을 한 줄로 */}
          <div className="flex flex-col gap-2">
            <Label>살 때 1{packLabel}에 몇 {unitLabel} 들어 있나요?</Label>
            <div className="flex items-center gap-2">
              <span className="text-body font-bold text-ink">1</span>
              <span className="relative w-24 shrink-0">
                <select
                  aria-label="구매 단위"
                  value={packLabel}
                  onChange={(e) => setPackLabel(e.target.value)}
                  className={`${inputCls} appearance-none pr-8`}
                >
                  {withCurrent(PACK_LABELS, item?.purchaseUnit).map((p) => (
                    <option key={p}>{p}</option>
                  ))}
                </select>
                <ChevronDown size={16} aria-hidden="true" className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2 text-ink-sub" />
              </span>
              <span className="text-body font-bold text-ink">=</span>
              <div className="min-w-0 flex-1">
                <NumberField
                  value={packSize}
                  onChange={setPackSize}
                  suffix={unitLabel}
                  placeholder={singlePiece ? '1' : '1000'}
                  invalid={triedSave && !!packSizeError}
                  errorId={PACK_ERROR_ID}
                />
              </div>
            </div>
            <InlineError id={PACK_ERROR_ID}>{triedSave ? packSizeError : ''}</InlineError>
            <p className="text-caption text-ink-sub">
              {unit === 'EA' && packLabel === '개'
                ? '낱개로 사서 낱개로 쓰면 비워 두세요. 1개로 저장돼요.'
                : `메뉴에는 ${unitLabel}로 쓰고 살 때는 ${withRo(packLabel)} 사요. 이 숫자로 팔린 만큼 재고에서 빼고, 몇 ${packLabel} 주문할지 계산해요.`}
            </p>
          </div>

          <div className="flex flex-col gap-1.5">
            <NumberField
              label={`구매 단가 · 1${packLabel}`}
              value={packPrice}
              onChange={setPackPrice}
              suffix="원"
              placeholder="예: 2800"
              invalid={!!packPriceError}
              errorId={PRICE_ERROR_ID}
            />
            <InlineError id={PRICE_ERROR_ID}>{packPriceError}</InlineError>
            {unitCost != null && (
              <p className="text-caption text-ink-sub">
                {unitLabel === '개' ? '1개' : `1${unitLabel}`}당 {unitCost.toLocaleString('ko-KR', { maximumFractionDigits: 4 })}원으로 원가를 계산해요
              </p>
            )}
          </div>
          {supplier.tab === 'online' && (
            <p className="-mt-2 text-caption text-ink-sub">
              {filledFromPick && filled.mismatch
                ? '고른 상품의 용량 단위가 관리 단위와 달라요. 1개에 몇 들어 있는지는 직접 입력해 주세요.'
                : filledFromPick
                  ? '고른 상품의 용량 · 가격으로 채웠어요. 실제로 사는 값과 다르면 고쳐 주세요.'
                  : '온라인에서 사는 상품의 용량 · 가격이에요. 다르면 고쳐 주세요.'}
            </p>
          )}
        </>
      )}

      <ButtonLoading loading={save.isPending} loadingText="저장하고 있어요" onClick={saveItem}>
        저장
      </ButtonLoading>
    </Frame>
  )
}

/**
 * 주요 거래처 고르기 상태. 처음 값은 서버 구매 설정에서. 품목마다 하나만 고른다:
 *   오프라인 거래처: 이 매장 거래처(직접 주문 · 연동) 중 하나 / 온라인: 특정 상품 페이지 주소
 *   온라인 상품 주소의 거래처는 주소로 정한다 (쿠팡 · 네이버 쇼핑, 그 밖은 사이트 주소). 상품 주소는 주 거래처가 있어야 저장된다
 *   지금 온라인 거래처와 같은 사이트의 주소면(주소를 안 고쳤을 때 포함) 그 거래처를 그대로 둔다 — 이름 · 배송 기간이 바뀌지 않게
 *   주요 거래처는 필수다 (#615): 아무것도 고르지 않았으면(온라인 주소를 지움 · 오프라인에서 아무것도 안 고름) 저장을 막고 카드에 알린다
 *   모바일 화면은 주소 대신 "쇼핑몰에서 찾아보기": 제휴 쇼핑몰에서 고른 상품(picked)이 있으면 그 쇼핑몰 거래처(mallKey)를 주 거래처로,
 *   상품 번호 · 옵션 · 상품 주소를 구매 설정으로 저장한다 (returned = 쇼핑몰에서 돌아온 주소 · 입력하던 값)
 */
function useSupplierChoice(setting, returned) {
  const current = setting?.defaultSupplierId ? { id: setting.defaultSupplierId, name: setting.supplierName, orderChannel: setting.orderChannel } : null
  const currentKind = supplierKind(current)
  const config = setting?.purchaseConfig ?? null

  // 저장은 지금 보이는 탭의 값만 쓴다 (다른 탭에 입력한 값은 탭을 다시 열면 그대로 있다)
  const [tab, setTab] = useState(returned || currentKind === 'online' ? 'online' : 'offline')
  const [regularId, setRegularId] = useState(currentKind && currentKind !== 'online' ? current.id : null)
  const [productUrl, setProductUrl] = useState(currentKind === 'online' ? (config?.productUrl ?? '') : '')

  // 쇼핑몰에서 고른 상품: 돌아온 주소의 상품(쇼핑몰 목록을 읽은 뒤에 알 수 있다)이 처음 값, 다시 고르거나 지우면 그 값
  const malls = useMallConnections()
  const [pickEdit, setPickEdit] = useState(undefined)
  const returnedPick = returned ? mallPickFrom(returned.search, malls.data) : null
  const online = tab === 'online'
  const picked = online ? (pickEdit !== undefined ? pickEdit : returnedPick) : null
  const url = productUrl.trim()
  const productUrlError = !online || url === '' ? '' : !isWebUrl(url) ? 'http:// 또는 https:// 로 시작하는 주소를 넣어 주세요' : ''
  const validUrl = online && url !== '' && !productUrlError
  // 지금 온라인 거래처를 그대로 두는 경우
  //   - 같은 사이트의 상품 주소 (예: '마켓컬리' 거래처 + kurly.com 주소면 새 'kurly.com' 거래처를 만들지 않는다)
  //   - 예전에 정한 쇼핑몰 검색(상품 주소 없이 검색어로 찾기)에서 주소를 비워 둠
  const keepsShop = online && !picked && currentKind === 'online' &&
    (validUrl ? shopNameFromUrl(url) === shopNameFromUrl(config?.productUrl ?? '') : url === '' && !config?.productUrl)
  const keptShop = keepsShop ? current : null
  const shopName = validUrl && !keptShop && !picked ? shopNameFromUrl(url) : null
  const offlineId = online ? null : regularId
  const missing = !shopName && !keptShop && !picked && offlineId == null // 주요 거래처를 고르지 않음 (#615: 필수라 저장을 막는다)

  // 배송 기간 (#118 보완): 고른 공급처의 값. 거래처 값이라 그 거래처의 다른 품목에도 적용된다. 공급처를 바꿔도 입력한 값은 거래처별로 기억한다
  const suppliers = useSuppliers()
  const list = suppliers.data ?? []
  const leadTarget = offlineId != null
    ? (list.find((s) => s.id === offlineId) ?? null)
    : picked
      ? (list.find((s) => s.mallKey === picked.mallKey) ?? { name: picked.mallName, mallKey: picked.mallKey })
      : shopName
      ? (list.find((s) => s.name === shopName) ?? { name: shopName })
      : keptShop
        ? (list.find((s) => s.id === keptShop.id) ?? null)
        : null
  const leadKey = leadTarget ? (leadTarget.id ?? `new:${leadTarget.name}`) : null
  const [leadTimeEdits, setLeadTimeEdits] = useState(returned?.draft?.leadTimeEdits ?? {})
  const leadTimeText = leadKey == null ? '' : (leadTimeEdits[leadKey] ?? (leadTarget.leadTimeDays == null ? '' : String(leadTarget.leadTimeDays)))
  const setLeadTimeText = (text) => setLeadTimeEdits((edits) => ({ ...edits, [leadKey]: text }))
  const leadTimeError = leadKey == null ? '' : leadTimeProblem(leadTimeText)

  /** 저장 요청에 붙일 공급처. 새 품목에서 아무것도 고르지 않았으면 구매 설정을 저장하지 않는다 */
  const toSave = ({ isNew }) => {
    let supplier
    let supplierChanged
    let product = validUrl ? { productUrl: url } : {}
    if (picked) {
      // 고른 상품은 앞 상품 칸을 지우고 새로 넣는다 (supplierChanged)
      supplier = { mall: { mallKey: picked.mallKey, name: picked.mallName } }
      supplierChanged = true
      product = { productRef: picked.productRef, optionId: picked.optionId ?? '', productUrl: picked.productUrl }
    } else if (shopName) {
      supplier = { shopName }
      supplierChanged = !(currentKind === 'online' && current.name === shopName)
    } else if (keptShop) {
      supplier = { supplierId: keptShop.id }
      supplierChanged = false
    } else {
      supplier = { supplierId: offlineId }
      supplierChanged = offlineId !== (current?.id ?? null)
    }
    const purchaseConfig = nextPurchaseConfig(config, { supplierChanged, ...product })
    if (isNew && !supplier.mall && !supplier.shopName && !supplier.supplierId) return {}
    // 배송 기간은 고친 거래처가 있을 때만 보낸다 (새 온라인 거래처는 만들 때 함께)
    if (leadKey != null && (leadTimeEdits[leadKey] !== undefined || !leadTarget.id)) {
      supplier.leadTimeDays = parseLeadTime(leadTimeText)
      if (leadTarget.id && !shopName && !picked) supplier.current = leadTarget
    }
    return { supplier, purchaseConfig }
  }

  // 지금 주 거래처가 제휴 쇼핑몰이고 지정 상품이 있으면 카드에 보여 준다
  const currentMall = currentKind === 'online' ? list.find((s) => s.id === current.id && s.mallKey) : null
  const currentPick = currentMall && config?.productRef
    ? { mallName: currentMall.name, productName: null, productRef: config.productRef, productUrl: config.productUrl ?? null }
    : null

  return {
    tab, setTab, regularId, setRegularId, shopName, keptShop, current, missing,
    hasOnlineProduct: Boolean(picked || keptShop || shopName), // 온라인에서 살 상품(또는 쇼핑몰)이 정해졌는지
    picked, currentPick, setPickEdit, malls, leadTimeEdits,
    shopLabel: shopName ?? (keptShop && validUrl ? keptShop.name : null), // 상품 페이지를 열 쇼핑몰 이름
    productUrl, setProductUrl, productUrlError, toSave,
    leadTarget, leadTimeText, setLeadTimeText, leadTimeError,
  }
}

/** 주요 거래처 카드 — "주로 어디서 사나요?" 재고가 부족할 때 알려 줄 주문 방법을 정한다 (탭: 오프라인 거래처 / 온라인 상품 주소) */
function SupplierCard({ choice, showErrors, itemName, onFindInMall }) {
  const suppliers = useSuppliers()
  const desktop = useIsDesktop()
  const [sheet, setSheet] = useState(null) // { mode: 'add' } | { mode: 'phone', supplier }
  const [removing, setRemoving] = useState(null) // 삭제를 묻는 거래처 (#567)
  const [mallSheet, setMallSheet] = useState(false)

  const list = suppliers.data ?? []
  const regulars = list.filter((s) => supplierKind(s) !== 'online')
  const selected = list.find((s) => s.id === choice.regularId) ?? null

  return (
    <Card tone="tint">
      <HeadRow title="주요 거래처" size="text-base" />
      <P>주로 어디서 사나요? 하나만 정해 두면 재고가 부족할 때 그곳 기준으로 발주 추천을 만들어요.</P>
      <SegmentedControl
        label="주요 거래처 종류"
        value={choice.tab}
        onChange={choice.setTab}
        items={[
          { value: 'offline', label: '오프라인' },
          { value: 'online', label: '온라인' },
        ]}
      />

      {choice.tab === 'offline' ? (
        <div className="flex flex-col gap-2">
          {suppliers.isError && <p className="text-label text-danger">{suppliers.error.message}</p>}
          {suppliers.isPending && <p className="text-label text-ink-sub">거래처를 불러오는 중이에요</p>}
          {regulars.length > 0 && (
            <ChoiceChips
              label="오프라인 거래처"
              value={choice.regularId}
              onChange={choice.setRegularId}
              items={regulars.map((s) => ({ value: s.id, label: s.name }))}
            />
          )}
          {suppliers.isSuccess && regulars.length === 0 && <P>아직 오프라인 거래처가 없어요. 가게 이름과 전화번호를 추가해 주세요.</P>}
          {selected && <RegularHint supplier={selected} onAddPhone={() => setSheet({ mode: 'phone', supplier: selected })} />}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Button variant="text" onClick={() => setSheet({ mode: 'add' })}>
              + 오프라인 거래처 추가
            </Button>
            {/* 이 품목에 저장된 주 거래처는 지우면 409라서 버튼 대신 안내를 둔다 */}
            {selected && selected.id !== choice.current?.id && (
              <Button variant="text" onClick={() => setRemoving(selected)}>
                {selected.name} 삭제
              </Button>
            )}
          </div>
          {selected && selected.id === choice.current?.id && (
            <P>{selected.name}을(를) 지우려면 이 품목의 거래처를 다른 거래처로 바꿔 저장한 뒤 지울 수 있어요.</P>
          )}
        </div>
      ) : !desktop && !onFindInMall ? (
        // 팝업(메뉴 레시피의 품목 등록)에서는 쇼핑몰에 다녀올 수 없다: 다녀오면 팝업을 연 화면의 입력이 사라진다
        <P>여기서는 쇼핑몰 상품을 고를 수 없어요. 오프라인 거래처로 먼저 저장하고, 재고 화면의 품목 수정에서 쇼핑몰 상품으로 바꿔 주세요.</P>
      ) : !desktop ? (
        // 지금은 모든 기기가 여기다 (useIsDesktop() = false). 아래 상품 주소 입력(데스크톱 분기)을 다시 살리면,
        // 제휴몰 상품 주소가 주소 이름의 BROWSER 거래처를 따로 만들지 않게(mallKey 거래처와 겹치지 않게) 함께 막아야 한다
        <MallPick choice={choice} itemName={itemName} onOpen={() => setMallSheet(true)} />
      ) : (
        <div className="flex flex-col">
          <TextField
            label="온라인 상품 주소"
            value={choice.productUrl}
            onChange={choice.setProductUrl}
            placeholder="https://www.coupang.com/vp/products/…"
            maxLength={500}
            inputMode="url"
            invalid={showErrors && !!choice.productUrlError}
            errorId={PRODUCT_URL_ERROR_ID}
          />
          <InlineError id={PRODUCT_URL_ERROR_ID}>{showErrors ? choice.productUrlError : ''}</InlineError>
          <p className="mt-1.5 text-caption text-ink-sub">
            {choice.shopLabel
              ? `부족할 때 ${choice.shopLabel}의 이 상품 페이지를 열어 드려요.`
              : choice.keptShop
                ? `지금은 ${choice.keptShop.name}에서 찾아 드려요. 상품 주소를 넣으면 그 상품 페이지를 바로 열어 드려요.`
                : '온라인에서 사는 상품이면 그 상품 페이지 주소를 붙여 넣어 주세요.'}
          </p>
        </div>
      )}

      {showErrors && choice.missing && (
        <p role="alert" className="rounded-input bg-warning-bg px-3 py-2.5 text-label text-ink">
          주요 거래처를 하나 골라 주세요. {choice.tab === 'offline' || !onFindInMall ? '오프라인 거래처를 고르면' : desktop ? '상품 주소를 넣으면' : '쇼핑몰에서 상품을 고르면'} 재고가 부족할 때 그곳 기준으로 발주 추천을 만들어요.
        </p>
      )}

      {choice.leadTarget && (
        <div className="flex flex-col">
          <TextField
            label={`배송 기간 (일) · ${choice.leadTarget.name}`}
            value={choice.leadTimeText}
            onChange={choice.setLeadTimeText}
            placeholder="예: 1 (당일이면 0)"
            maxLength={3}
            inputMode="numeric"
            invalid={showErrors && !!choice.leadTimeError}
            errorId={LEAD_TIME_ERROR_ID}
          />
          <InlineError id={LEAD_TIME_ERROR_ID}>{showErrors ? choice.leadTimeError : ''}</InlineError>
          <p className="text-caption text-ink-sub">
            {choice.leadTimeText.trim() === ''
              ? '주문하고 받기까지 며칠 걸리나요? 비워 두면 언제 주문해야 할지(발주 검토 기준)를 계산하지 못해요.'
              : `주문하고 받기까지 걸리는 날이에요. ${choice.leadTarget.name}에서 사는 다른 품목에도 함께 적용돼요.`}
          </p>
        </div>
      )}

      {onFindInMall && <MallSheet open={mallSheet} malls={choice.malls} onClose={() => setMallSheet(false)} onPick={onFindInMall} />}

      <DeleteSupplierSheet
        key={removing ? `delete-${removing.id}` : 'delete-closed'}
        supplier={removing}
        onClose={() => setRemoving(null)}
        onDeleted={(id) => {
          if (choice.regularId === id) choice.setRegularId(null)
          setRemoving(null)
        }}
      />

      <SupplierSheet
        key={sheet ? `${sheet.mode}-${sheet.supplier?.id ?? 'new'}` : 'closed'}
        sheet={sheet}
        names={list.map((s) => s.name.trim())}
        onClose={() => setSheet(null)}
        onSaved={(saved) => {
          if (sheet?.mode === 'add') choice.setRegularId(saved.id)
          setSheet(null)
        }}
      />
    </Card>
  )
}

/**
 * 온라인 (모바일) — 주소를 손으로 넣는 대신 제휴 쇼핑몰에서 상품을 골라 온다.
 *   고른 상품(또는 지금 지정 상품)을 보여 주고, [쇼핑몰에서 찾아보기]로 쇼핑몰 고르기 시트를 연다
 */
function MallPick({ choice, itemName, onOpen }) {
  const shown = choice.picked ?? (choice.keptShop ? choice.currentPick : null)
  const named = itemName.trim() !== ''
  return (
    <div className="flex flex-col gap-2">
      {shown && (
        <div className="flex items-start gap-2 rounded-input bg-surface px-3.5 py-3">
          <div className="min-w-0 flex-1">
            <p className="text-caption text-ink-sub">
              {shown.mallName}
              {shown.sellerName && shown.sellerName !== shown.mallName ? ` · 판매 ${shown.sellerName}` : ''}
            </p>
            <p className="text-label font-bold text-ink">{shown.productName ?? `상품 번호 ${shown.productRef}`}</p>
            {shown.productUrl && (
              <a href={shown.productUrl} target="_blank" rel="noopener noreferrer" className="text-caption text-woori-blue underline">
                상품 페이지 보기
              </a>
            )}
          </div>
          {choice.picked && (
            <Button variant="text" full={false} onClick={() => choice.setPickEdit(null)}>
              지우기
            </Button>
          )}
        </div>
      )}
      <Button variant="outline" onClick={onOpen} disabled={!named}>
        {shown ? '다른 상품 찾아보기' : '쇼핑몰에서 찾아보기'}
      </Button>
      <p className="text-caption text-ink-sub">
        {!named
          ? '품목명을 먼저 입력해 주세요. 그 이름으로 쇼핑몰에서 찾아 드려요.'
          : shown
            ? `부족할 때 ${shown.mallName}의 이 상품 페이지를 열어 드려요.`
            : `쇼핑몰에서 '${itemName.trim()}' 상품을 보고, 고른 상품의 [등록]을 누르면 여기로 돌아와요.`}
      </p>
    </div>
  )
}

/** 쇼핑몰 고르기 시트 — 제휴 쇼핑몰 중 주소를 아는 곳만 */
function MallSheet({ open, malls, onClose, onPick }) {
  const list = (malls.data ?? []).filter((m) => m.baseUrl)
  return (
    <Sheet open={open} onOpenChange={(next) => !next && onClose()} title="쇼핑몰에서 찾아보기" description="어느 쇼핑몰에서 찾아볼까요?">
      <div className="flex flex-col gap-2">
        {malls.isPending && <p className="text-label text-ink-sub">쇼핑몰을 불러오는 중이에요</p>}
        {malls.isError && <p className="text-label text-danger">{malls.error.message}</p>}
        {malls.isSuccess && list.length === 0 && <P small>찾아볼 수 있는 쇼핑몰이 없어요.</P>}
        {list.map((m) => (
          <Button key={m.mallKey} variant="outline" onClick={() => onPick(m)}>
            {m.mallName}
          </Button>
        ))}
      </div>
    </Sheet>
  )
}

/** 고른 오프라인 거래처 안내 (#584): 부족하면 이 가게 기준으로 발주 추천을 만든다. 전화 · 문자는 승인 뒤 연락 화면에서만 */
//   오프라인은 연동 거래처(API)여도 같은 문구로 안내한다
function RegularHint({ supplier, onAddPhone }) {
  if (supplier.contact)
    return (
      <P small>
        부족하면 {supplier.name} 기준으로 발주 추천을 만들어요. 승인하면 {supplier.contact}로 연락할 수 있어요.
      </P>
    )
  return (
    <div className="flex items-center gap-2">
      <Pill tone="amberWhite">전화번호 없음</Pill>
      <Button variant="text" onClick={onAddPhone}>
        전화번호 추가
      </Button>
    </div>
  )
}

/**
 * 오프라인 거래처 삭제 확인 시트 (#567). 주문한 기록이 있거나 다른 품목이 주요 거래처로 쓰면 서버가 409 로 막고, 그 문구를 그대로 보여 준다.
 * 이 품목에 저장된 주요 거래처도 '쓰는 품목'이라 지우려면 먼저 다른 거래처로 바꿔 저장해야 한다
 */
function DeleteSupplierSheet({ supplier, onClose, onDeleted }) {
  const remove = useDeleteSupplier()
  const [serverError, setServerError] = useState('')
  const submit = () => {
    if (!supplier || remove.isPending) return
    setServerError('')
    remove.mutate(supplier.id, {
      onSuccess: () => {
        toast(`거래처를 삭제했어요 · ${supplier.name}`)
        onDeleted(supplier.id)
      },
      onError: (err) => setServerError(err.message),
    })
  }
  return (
    <Sheet
      open={!!supplier}
      onOpenChange={(open) => !open && onClose()}
      title={`${supplier?.name ?? ''} 삭제`}
      description="거래처 목록에서 지워요. 주문한 기록이 있거나 이 거래처를 주요 거래처로 쓰는 품목이 있으면 지울 수 없어요."
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <ButtonLoading loading={remove.isPending} loadingText="삭제 중" onClick={submit}>
            삭제
          </ButtonLoading>
        </>
      }
    >
      {serverError && <p role="alert" className="text-label text-danger">{serverError}</p>}
    </Sheet>
  )
}

/** 오프라인 거래처 추가 (이름 + 전화번호) · 전화번호 추가 시트 */
function SupplierSheet({ sheet, names, onClose, onSaved }) {
  const create = useCreateSupplier()
  const update = useUpdateSupplier()
  const adding = sheet?.mode === 'add'
  const [name, setName] = useState('')
  const [phone, setPhone] = useState('')
  const [tried, setTried] = useState(false)
  const [serverError, setServerError] = useState('')

  const trimmed = name.trim()
  const nameProblem = !adding ? '' : !trimmed ? '가게 이름을 입력해 주세요' : names.includes(trimmed) ? '이미 있는 거래처예요' : ''
  const phoneProblem = !phone.trim() ? '전화번호를 입력해 주세요' : !isPhone(phone) ? '전화번호를 확인해 주세요 (예: 02-123-4567)' : ''
  const problem = nameProblem || phoneProblem
  const error = (tried && problem) || serverError
  const pending = create.isPending || update.isPending

  const submit = () => {
    setTried(true)
    setServerError('')
    if (problem || pending) return
    const done = {
      onSuccess: (saved) => {
        toast(adding ? `오프라인 거래처를 추가했어요 · ${saved.name}` : '전화번호를 저장했어요')
        onSaved(saved)
      },
      onError: (err) => setServerError(err.message),
    }
    if (adding) create.mutate({ name: trimmed, orderChannel: 'MANUAL', contact: phone.trim() }, done)
    else {
      const s = sheet.supplier
      update.mutate({ supplierId: s.id, body: { name: s.name, orderChannel: s.orderChannel, contact: phone.trim(), leadTimeDays: s.leadTimeDays, mallKey: s.mallKey ?? null } }, done)
    }
  }

  return (
    <Sheet
      open={!!sheet}
      onOpenChange={(open) => !open && onClose()}
      title={adding ? '오프라인 거래처 추가' :`${sheet?.supplier?.name ?? ''} 전화번호`}
      description="발주 추천을 승인한 뒤 이 번호로 전화 · 문자를 보낼 수 있어요."
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <ButtonLoading loading={pending} loadingText="저장 중" onClick={submit}>
            {adding ? '추가' : '저장'}
          </ButtonLoading>
        </>
      }
    >
      <div className="flex flex-col gap-3" onKeyDown={(e) => e.key === 'Enter' && submit()}>
        {adding && (
          <TextField label="가게 이름" value={name} onChange={setName} placeholder="예: □□식자재" maxLength={100} autoFocus
            invalid={tried && !!nameProblem} errorId={SHEET_ERROR_ID} />
        )}
        <TextField label="전화번호" value={phone} onChange={(v) => setPhone(formatPhoneInput(v))} placeholder="예: 02-123-4567" maxLength={30} inputMode="tel"
          autoFocus={!adding} invalid={tried && !nameProblem && !!phoneProblem} errorId={SHEET_ERROR_ID} />
        <InlineError id={SHEET_ERROR_ID}>{error}</InlineError>
      </div>
    </Sheet>
  )
}
