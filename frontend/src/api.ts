import type { Order, PaymentConfirmation, Product } from './types'

const orderApi = import.meta.env.VITE_ORDER_API_URL ?? 'http://localhost:8083'
const paymentApi = import.meta.env.VITE_PAYMENT_API_URL ?? 'http://localhost:8088'
const productApi = import.meta.env.VITE_PRODUCT_API_URL ?? 'http://localhost:8082'

class ApiError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, init)
  const payload = await response.json()
  if (!response.ok || payload.status >= 400) {
    throw new ApiError(response.status, payload.message || '요청을 처리하지 못했습니다.')
  }
  return payload.data as T
}

function userHeaders(userId: string) {
  return { 'Content-Type': 'application/json', 'X-User-Id': userId }
}

export function fetchProducts() {
  return request<Product[]>(`${productApi}/api/v1/products`)
}

export async function createOrder(userId: string, body: unknown): Promise<Order> {
  const json = JSON.stringify(body)
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(json))
  const fingerprint = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('')
  const storageKey = `order-attempt:${userId}`
  const [savedFingerprint, savedKey, savedOrderId] = (sessionStorage.getItem(storageKey) ?? '').split(':')
  const sameAttempt = savedFingerprint === fingerprint && !!savedKey
  const key = sameAttempt ? savedKey : crypto.randomUUID()
  const attempt = `${fingerprint}:${key}`
  if (!sameAttempt) sessionStorage.setItem(storageKey, attempt)

  let order: Order
  if (sameAttempt && savedOrderId) {
    order = await fetchOrder(userId, savedOrderId)
  } else {
    try {
      order = await request<Order>(`${orderApi}/api/v1/orders`, {
        method: 'POST', headers: { ...userHeaders(userId), 'Idempotency-Key': key }, body: json,
      })
    } catch (error) {
      // 재고 없음·부족으로 거절된 요청만 정리하고, 응답 유실 시에는 같은 키로 재시도한다.
      if (error instanceof ApiError && (error.status === 404 || error.status === 409)
        && sessionStorage.getItem(storageKey) === attempt) {
        sessionStorage.removeItem(storageKey)
      }
      throw error
    }
  }
  const current = sessionStorage.getItem(storageKey)
  if (current !== attempt && current !== `${attempt}:${order.orderId}`) return order
  if (order.status === 'PENDING' || order.status === 'AWAITING_PAYMENT') {
    sessionStorage.setItem(storageKey, `${attempt}:${order.orderId}`)
  } else {
    // 승인 응답 유실 후 사용자가 다시 주문한 경우, 기존 주문의 실패가 확인돼야 새 키를 발급한다.
    const retryFailedPayment = sameAttempt && savedOrderId === order.orderId
      && order.status === 'FAILED' && isConfirmationPending(userId, order.orderId)
    sessionStorage.removeItem(storageKey)
    sessionStorage.removeItem(confirmationKey(userId, order.orderId))
    if (retryFailedPayment) return createOrder(userId, body)
  }
  return order
}

export function fetchOrders(userId: string) {
  return request<{ content: Order[] }>(`${orderApi}/api/v1/orders?page=0&size=20`, {
    headers: userHeaders(userId),
  })
}

export function fetchOrder(userId: string, orderId: string) {
  return request<Order>(`${orderApi}/api/v1/orders/${orderId}`, { headers: userHeaders(userId) })
}

export function cancelOrder(userId: string, orderId: string) {
  return request<{ orderId: string; status: string }>(`${orderApi}/api/v1/orders/${orderId}/cancel`, {
    method: 'POST', headers: userHeaders(userId),
  })
}

function confirmationKey(userId: string, orderId: string) {
  return `payment-confirming:${userId}:${orderId}`
}

export function isConfirmationPending(userId: string, orderId: string) {
  return sessionStorage.getItem(confirmationKey(userId, orderId)) !== null
}

export async function confirmPayment(userId: string, paymentKey: string, orderId: string, amount: number) {
  const marker = confirmationKey(userId, orderId)
  sessionStorage.setItem(marker, '1')
  const result = await request<PaymentConfirmation>(`${paymentApi}/api/v1/payments/toss/confirm`, {
    method: 'POST', headers: userHeaders(userId),
    body: JSON.stringify({ paymentKey, orderId, amount }),
  })
  if (result.status === 'CONFIRMED' || result.status === 'FAILED' || result.status === 'REFUNDED') {
    const storageKey = `order-attempt:${userId}`
    if (sessionStorage.getItem(storageKey)?.split(':')[2] === orderId) sessionStorage.removeItem(storageKey)
    sessionStorage.removeItem(marker)
  }
  return result
}
