import type { Order, PaymentConfirmation, Product } from './types'

const orderApi = import.meta.env.VITE_ORDER_API_URL ?? 'http://localhost:8083'
const paymentApi = import.meta.env.VITE_PAYMENT_API_URL ?? 'http://localhost:8088'
const productApi = import.meta.env.VITE_PRODUCT_API_URL ?? 'http://localhost:8082'

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, init)
  const payload = await response.json()
  if (!response.ok || payload.status >= 400) {
    throw new Error(payload.message || '요청을 처리하지 못했습니다.')
  }
  return payload.data as T
}

function userHeaders(userId: string) {
  return { 'Content-Type': 'application/json', 'X-User-Id': userId }
}

export function fetchProducts() {
  return request<Product[]>(`${productApi}/api/v1/products`)
}

export function createOrder(userId: string, body: unknown) {
  return request<Order>(`${orderApi}/api/v1/orders`, {
    method: 'POST', headers: userHeaders(userId), body: JSON.stringify(body),
  })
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

export function confirmPayment(userId: string, paymentKey: string, orderId: string, amount: number) {
  return request<PaymentConfirmation>(`${paymentApi}/api/v1/payments/toss/confirm`, {
    method: 'POST', headers: userHeaders(userId),
    body: JSON.stringify({ paymentKey, orderId, amount }),
  })
}
