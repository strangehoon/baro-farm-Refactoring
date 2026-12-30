import { useEffect, useMemo, useState } from 'react'
import { loadTossPayments } from '@tosspayments/tosspayments-sdk'
import { cancelOrder, confirmPayment, createOrder, fetchOrder, fetchOrders, fetchProducts, isConfirmationPending } from '../api'
import type { CartLine, Order, Product } from '../types'

const clientKey = import.meta.env.VITE_TOSS_CLIENT_KEY as string | undefined

function money(value: number) {
  return new Intl.NumberFormat('ko-KR').format(value)
}

const orderStatusLabels: Record<string, string> = {
  PENDING: '주문 접수',
  AWAITING_PAYMENT: '결제 대기',
  EXPIRATION_PENDING: '결제 만료 처리 중',
  CONFIRMED: '결제 완료',
  CANCEL_PENDING: '취소 처리 중',
  CANCEL_FAILED: '취소 실패 · 환불되지 않았습니다',
  CANCELED: '취소 완료',
  FAILED: '주문 실패',
  REFUND_PENDING: '주문 실패 · 환불 처리 중',
  REFUNDED: '주문 실패 · 환불 완료',
  REFUND_FAILED: '주문 실패 · 환불 실패',
  EXPIRED: '결제 만료',
  PREPARING: '배송 준비 중',
  COMPLETED: '배송 완료',
}

function orderStatusLabel(status: string) {
  return orderStatusLabels[status] ?? status
}

function orderStatusClass(status: string) {
  return status.toLowerCase().replaceAll('_', '-')
}

const CART_STORAGE_KEY = 'baro-cart'

function isCartLine(value: unknown): value is CartLine {
  if (!value || typeof value !== 'object') return false
  const line = value as Partial<CartLine>
  const product = line.product
  const inventory = line.inventory
  return !!product && typeof product.productId === 'string'
    && typeof product.name === 'string'
    && typeof product.categoryCode === 'string'
    && typeof product.sellerId === 'string'
    && typeof product.price === 'number' && Number.isFinite(product.price)
    && Array.isArray(product.inventories)
    && !!inventory && typeof inventory.inventoryId === 'string'
    && typeof inventory.availableQuantity === 'number' && Number.isFinite(inventory.availableQuantity)
    && typeof line.quantity === 'number' && Number.isInteger(line.quantity) && line.quantity > 0
}

function loadCart(): CartLine[] {
  try {
    const savedCart = localStorage.getItem(CART_STORAGE_KEY)
    if (!savedCart) return []
    const parsed: unknown = JSON.parse(savedCart)
    return Array.isArray(parsed) ? parsed.filter(isCartLine) : []
  } catch {
    return []
  }
}

export default function App() {
  const [products, setProducts] = useState<Product[]>([])
  const [cart, setCart] = useState<CartLine[]>(loadCart)
  const [userId, setUserId] = useState(() => localStorage.getItem('baro-user-id') ?? '')
  const [orders, setOrders] = useState<Order[]>([])
  const [selectedOrder, setSelectedOrder] = useState<Order | null>(null)
  const [view, setView] = useState<'shop' | 'orders'>('shop')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [shipping, setShipping] = useState({ receiverName: '', phone: '', email: '', zipCode: '', address: '', addressDetail: '', deliveryMemo: '' })
  const total = useMemo(() => cart.reduce((sum, line) => sum + line.product.price * line.quantity, 0), [cart])

  useEffect(() => {
    if (!error) return
    window.alert(error)
    setError('')
  }, [error])

  useEffect(() => {
    try {
      localStorage.setItem(CART_STORAGE_KEY, JSON.stringify(cart))
    } catch {
      // Keep the in-memory cart usable when browser storage is unavailable.
    }
  }, [cart])

  useEffect(() => {
    fetchProducts().then(setProducts).catch((reason: Error) => setError(reason.message))
    const params = new URLSearchParams(location.search)
    const paymentKey = params.get('paymentKey')
    const orderId = params.get('orderId')
    const amount = Number(params.get('amount'))
    if (paymentKey && orderId && amount && userId) {
      history.replaceState({}, '', '/')
      confirmPayment(userId, paymentKey, orderId, amount)
        .then(result => {
          if (result.status === 'CONFIRMED') {
            setNotice('결제가 완료됐습니다.')
            setCart([])
            history.replaceState({}, '', '/')
          } else if (result.status === 'PENDING') {
            setNotice('결제 확인 중입니다. 주문 내역에서 상태를 확인해 주세요.')
          } else if (result.status === 'FAILED') {
            setError('결제가 승인되지 않았습니다. 장바구니에서 다시 주문해 주세요.')
          } else {
            setError('결제가 취소 또는 환불되어 완료되지 않았습니다.')
          }
        })
        .catch((reason: unknown) => {
          if (reason instanceof TypeError) {
            window.alert('결제 서버에 연결할 수 없어 결제를 확인하지 못했습니다.')
            return
          }
          setError(reason instanceof Error ? reason.message : '결제를 확인하지 못했습니다.')
        })
    } else if (params.has('code')) {
      setError(`결제가 취소되거나 실패했습니다. ${params.get('message') ?? ''}`)
      history.replaceState({}, '', '/')
    }
  }, [userId])

  function saveUserId(value: string) {
    setUserId(value)
    localStorage.setItem('baro-user-id', value)
  }

  function addToCart(product: Product) {
    const inventory = product.inventories.find(item => item.availableQuantity > 0)
    if (!inventory) { setError('현재 주문 가능한 재고가 없습니다.'); return }
    setError('')
    setCart(current => {
      const found = current.find(line => line.inventory.inventoryId === inventory.inventoryId)
      if (found) return current.map(line => line === found
        ? { ...line, quantity: Math.min(line.quantity + 1, inventory.availableQuantity) } : line)
      return [...current, { product, inventory, quantity: 1 }]
    })
  }

  function updateQuantity(inventoryId: string, quantity: number) {
    setCart(current => current.flatMap(line => line.inventory.inventoryId !== inventoryId
      ? [line]
      : quantity <= 0 ? [] : [{ ...line, quantity: Math.min(quantity, line.inventory.availableQuantity) }]))
  }

  async function preparePayment(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!userId) { setError('주문에 사용할 사용자 UUID를 입력해 주세요.'); return }
    if (!cart.length) { setError('장바구니에 상품을 담아 주세요.'); return }
    if (!clientKey) { setError('VITE_TOSS_CLIENT_KEY를 설정해 주세요.'); return }
    setBusy(true); setError('')
    try {
      const toss = await loadTossPayments(clientKey)
      const payment = toss.payment({ customerKey: userId })
      const orderName = cart.length === 1 ? cart[0].product.name : `${cart[0].product.name} 외 ${cart.length - 1}건`
      const order = await createOrder(userId, {
        ...shipping,
        items: cart.map(({ product, inventory, quantity }) => ({
          productId: product.productId, productName: product.name, categoryCode: product.categoryCode,
          inventoryId: inventory.inventoryId, sellerId: product.sellerId, quantity, unitPrice: product.price,
        })),
      })
      if (order.status !== 'AWAITING_PAYMENT') {
        setNotice(order.status === 'PENDING' ? '주문 접수 중입니다. 잠시 후 다시 확인해 주세요.' : orderStatusLabel(order.status))
        return
      }
      if (isConfirmationPending(userId, order.orderId)) {
        setNotice('결제 확인 중입니다. 주문 내역에서 상태를 확인해 주세요.')
        return
      }
      await payment.requestPayment({
        method: 'CARD',
        amount: { currency: 'KRW', value: order.totalAmount },
        orderId: order.orderId,
        orderName,
        successUrl: `${location.origin}/`,
        failUrl: `${location.origin}/`,
        customerName: shipping.receiverName,
        customerEmail: shipping.email,
      })
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : '주문 처리 중 오류가 발생했습니다.')
    } finally { setBusy(false) }
  }
  async function loadOrders() {
    if (!userId) { setError('먼저 사용자 UUID를 입력해 주세요.'); return }
    setError(''); setBusy(true)
    try { setOrders((await fetchOrders(userId)).content ?? []) }
    catch (reason) { setError(reason instanceof Error ? reason.message : '주문을 불러오지 못했습니다.') }
    finally { setBusy(false) }
  }

  async function cancel(orderId: string) {
    if (!userId) return
    setBusy(true); setError('')
    try {
      const result = await cancelOrder(userId, orderId)
      setOrders(current => current.map(order => order.orderId === orderId
        ? { ...order, status: result.status }
        : order))
      setNotice(result.status === 'CANCEL_PENDING'
        ? '주문 취소 요청을 접수했습니다. 결제 취소가 처리 중입니다.'
        : '주문이 취소되었습니다.')
    }
    catch (reason) { setError(reason instanceof Error ? reason.message : '주문 취소에 실패했습니다.') }
    finally { setBusy(false) }
  }

  async function showOrder(orderId: string) {
    if (!userId) return
    setBusy(true); setError('')
    try {
      setSelectedOrder(await fetchOrder(userId, orderId))
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : '주문 상세를 불러오지 못했습니다.')
    } finally { setBusy(false) }
  }
  return <main className="shell">
    <header className="topbar"><a className="brand" href="#top" onClick={() => setView('shop')}><span>바로팜</span><small>농장에서 식탁까지</small></a>
      <nav><button className={view === 'shop' ? 'nav active' : 'nav'} onClick={() => setView('shop')}>상품 보기</button><button className={view === 'orders' ? 'nav active' : 'nav'} onClick={() => { setView('orders'); void loadOrders() }}>주문 내역</button><span className="cart-count">장바구니 {cart.reduce((s, l) => s + l.quantity, 0)}</span></nav>
    </header>
    <section className="hero" id="top"><div><p className="eyebrow">FRESH FROM FARM</p><h1>오늘 수확한 신선함,<br /><em>바로</em> 만나보세요.</h1><p className="hero-copy">산지에서 바로 온 농산물을<br />필요한 만큼 정직하게 전합니다.</p><a href="#products" className="hero-link">신선한 상품 둘러보기 <span>↓</span></a></div><div className="hero-art"><div className="sun"/><div className="leaf leaf-one"/><div className="leaf leaf-two"/><div className="produce">🌾</div><span className="art-caption">오늘도 건강하게</span></div></section>
    {notice && <div className="alert success" role="status">{notice}<button onClick={() => setNotice('')}>닫기</button></div>}
    <div className="account"><label htmlFor="user-id">개발용 사용자 UUID</label><input id="user-id" value={userId} onChange={event => saveUserId(event.target.value)} placeholder="예: 550e8400-e29b-41d4-a716-446655440000" /></div>
    {view === 'shop' ? <>
      <section className="section-heading" id="products"><div><p className="eyebrow">SEASONAL PICK</p><h2>이번 주의 신선한 상품</h2></div><span>{products.length}가지 상품</span></section>
      {products.length === 0 ? <div className="empty">상품을 불러오는 중이거나 등록된 상품이 없습니다.</div> : <section className="products">{products.map((product, index) => <ProductCard key={product.productId} product={product} index={index} onAdd={addToCart} />)}</section>}
      <section className="checkout"><div className="checkout-title"><p className="eyebrow">YOUR ORDER</p><h2>장바구니와 배송 정보</h2></div><div className="checkout-grid"><div className="cart-lines">{cart.length === 0 ? <p className="muted">장바구니가 비어 있습니다.</p> : cart.map(line => <div className="cart-line" key={line.inventory.inventoryId}><div><strong>{line.product.name}</strong><small>{money(line.product.price)}원 · 재고 {line.inventory.availableQuantity}</small></div><div className="quantity"><button onClick={() => updateQuantity(line.inventory.inventoryId, line.quantity - 1)}>−</button><span>{line.quantity}</span><button onClick={() => updateQuantity(line.inventory.inventoryId, line.quantity + 1)}>+</button></div><b>{money(line.product.price * line.quantity)}원</b></div>)}<div className="total"><span>총 주문 금액</span><strong>{money(total)}원</strong></div></div>
        <form className="shipping" onSubmit={event => { void preparePayment(event) }}><div className="form-grid">{([['receiverName','받는 분'],['phone','연락처'],['email','이메일'],['zipCode','우편번호'],['address','주소'],['addressDetail','상세 주소']] as const).map(([key,label]) => <label key={key}>{label}<input required type={key === 'email' ? 'email' : 'text'} value={shipping[key]} onChange={event => setShipping({...shipping,[key]:event.target.value})} /></label>)}</div><label>배송 메모<input value={shipping.deliveryMemo} onChange={event => setShipping({...shipping,deliveryMemo:event.target.value})} placeholder="배송 시 요청사항" /></label><button className="primary" disabled={busy || !cart.length}>{busy ? '처리 중…' : '결제창 열기'}</button></form></div></section>
    </> : <section className="orders"><div className="section-heading"><div><p className="eyebrow">ORDER HISTORY</p><h2>나의 주문</h2></div><button className="secondary" onClick={() => void loadOrders()}>새로고침</button></div>{orders.length === 0 ? <div className="empty">주문 내역이 없습니다.</div> : orders.map(order => <article className="order-card" key={order.orderId}><div><small>{order.orderId}</small><h3>{order.items?.map(item => item.productName).join(', ')}</h3><p><span className={`status-badge status-${orderStatusClass(order.status)}`}>{orderStatusLabel(order.status)}</span> · {money(order.totalAmount)}원</p></div><div className="order-actions"><button className="secondary" onClick={() => void showOrder(order.orderId)}>상세</button>{order.status === 'CONFIRMED' && (
          <button className="secondary" disabled={busy} onClick={() => void cancel(order.orderId)}>취소</button>
        )}</div></article>)}</section>}
    {selectedOrder && <OrderDetailDialog order={selectedOrder} onClose={() => setSelectedOrder(null)} />}
    <footer><strong>바로팜</strong><span>좋은 땅에서 자란 좋은 먹거리</span></footer>
  </main>
}

function OrderDetailDialog({ order, onClose }: { order: Order; onClose: () => void }) {
  return <div className="detail-overlay" role="presentation"
    onMouseDown={event => { if (event.target === event.currentTarget) onClose() }}
    onKeyDown={event => { if (event.key === 'Escape') onClose() }}>
    <section className="detail-dialog" role="dialog" aria-modal="true" aria-labelledby="order-detail-title">
      <header className="detail-header">
        <div><p className="eyebrow">ORDER DETAIL</p><h2 id="order-detail-title">주문 상세</h2></div>
        <button className="secondary" aria-label="상세 닫기" autoFocus onClick={onClose}>닫기</button>
      </header>
      <div className="detail-summary"><span>{order.orderId}</span><span className={`status-badge status-${orderStatusClass(order.status)}`}>{orderStatusLabel(order.status)}</span><strong>{money(order.totalAmount)}원</strong></div>
      <h3>주문 상품</h3>
      <div className="detail-items">{order.items.map((item, index) => <div className="detail-item" key={`${item.productName}-${index}`}>
        <strong>{item.productName}</strong><span>{item.quantity}개 × {money(item.unitPrice)}원</span><b>{money(item.totalPrice)}원</b>
      </div>)}</div>
      <h3>배송 정보</h3>
      <dl className="detail-shipping">
        <dt>받는 분</dt><dd>{order.receiverName || '—'}</dd>
        <dt>연락처</dt><dd>{order.phone || '—'}</dd>
        <dt>이메일</dt><dd>{order.email || '—'}</dd>
        <dt>우편번호</dt><dd>{order.zipCode || '—'}</dd>
        <dt>주소</dt><dd>{[order.address, order.addressDetail].filter(Boolean).join(' ') || '—'}</dd>
        <dt>배송 메모</dt><dd>{order.deliveryMemo || '없음'}</dd>
      </dl>
    </section>
  </div>
}
function ProductCard({ product, index, onAdd }: { product: Product; index: number; onAdd: (product: Product) => void }) {
  const art = ['🍎', '🥔', '🌾'][index % 3]
  const stock = product.inventories.reduce((sum, item) => sum + item.availableQuantity, 0)
  return <article className="product-card"><div className={`product-art art-${index % 3}`}><span>{art}</span><small>오늘의 산지 직송</small></div><div className="product-info"><span className="category">{product.categoryCode}</span><h3>{product.name}</h3><div className="product-bottom"><strong>{money(product.price)}<small>원</small></strong><button aria-label={`${product.name} 장바구니 담기`} onClick={() => onAdd(product)}>담기 <span>＋</span></button></div><small className="stock">주문 가능 {stock}개</small></div></article>
}
