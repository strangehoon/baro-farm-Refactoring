import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { StrictMode } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('../api', () => ({
  cancelOrder: vi.fn(),
  confirmPayment: vi.fn(),
  createOrder: vi.fn(),
  fetchOrder: vi.fn(),
  fetchOrders: vi.fn(),
  fetchProducts: vi.fn(),
  isConfirmationPending: vi.fn(),
}))

vi.mock('@tosspayments/tosspayments-sdk', () => ({
  loadTossPayments: vi.fn(),
}))

const userId = '550e8400-e29b-41d4-a716-446655440000'

function productFixture() {
  return [{
    productId: 'product-1',
    name: 'Apple',
    categoryCode: 'FRUIT',
    sellerId: 'seller-1',
    price: 5000,
    inventories: [{
      inventoryId: 'inventory-1',
      quantity: 10,
      reservedQuantity: 0,
      availableQuantity: 10,
      unit: 1,
    }],
  }]
}

describe('API individual Toss payment flow', () => {
  afterEach(() => {
    cleanup()
    vi.restoreAllMocks()
    vi.unstubAllEnvs()
    window.history.replaceState({}, '', '/')
  })

  beforeEach(async () => {
    vi.resetModules()
    vi.clearAllMocks()
    vi.stubEnv('VITE_TOSS_CLIENT_KEY', '')
    localStorage.clear()
    sessionStorage.clear()
    vi.mocked((await import('../api')).isConfirmationPending).mockReturnValue(false)
  })

  it('does not create an order when the client key is missing', async () => {
    const api = await import('../api')
    const alert = vi.spyOn(window, 'alert').mockImplementation(() => {})
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(await screen.findByRole('button', { name: /Apple/ }))
    fireEvent.submit(document.querySelector('form')!)

    await waitFor(() => expect(alert).toHaveBeenCalledWith('VITE_TOSS_CLIENT_KEY를 설정해 주세요.'))
    expect(api.createOrder).not.toHaveBeenCalled()
  })

  it('creates the order and requests a card payment with the account API key flow', async () => {
    vi.stubEnv('VITE_TOSS_CLIENT_KEY', 'test_ck_account')
    const api = await import('../api')
    const toss = await import('@tosspayments/tosspayments-sdk')
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    vi.mocked(api.createOrder).mockResolvedValue({
        orderId: 'order-1', totalAmount: 5100, status: 'AWAITING_PAYMENT', items: [],
    })
    const payment = { requestPayment: vi.fn().mockResolvedValue(undefined) }
    vi.mocked(toss.loadTossPayments).mockResolvedValue({
      payment: vi.fn(() => payment),
    } as never)
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(await screen.findByRole('button', { name: /Apple/ }))
    fireEvent.submit(document.querySelector('form')!)

    await waitFor(() => expect(payment.requestPayment).toHaveBeenCalledOnce())
    expect(api.createOrder).toHaveBeenCalledOnce()
    expect(toss.loadTossPayments).toHaveBeenCalledWith('test_ck_account')
    expect(payment.requestPayment).toHaveBeenCalledWith(expect.objectContaining({
      method: 'CARD',
      amount: { currency: 'KRW', value: 5100 },
      orderId: 'order-1',
      orderName: 'Apple',
      successUrl: `${window.location.origin}/`,
      failUrl: `${window.location.origin}/`,
    }))
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('keeps the payment window closed while confirmation is pending', async () => {
    vi.stubEnv('VITE_TOSS_CLIENT_KEY', 'test_ck_account')
    const api = await import('../api')
    const toss = await import('@tosspayments/tosspayments-sdk')
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    vi.mocked(api.createOrder).mockResolvedValue({
      orderId: 'order-1', totalAmount: 5000, status: 'AWAITING_PAYMENT', items: [],
    })
    vi.mocked(api.isConfirmationPending).mockReturnValue(true)
    const requestPayment = vi.fn()
    vi.mocked(toss.loadTossPayments).mockResolvedValue({ payment: () => ({ requestPayment }) } as never)
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')
    render(<App />)
    fireEvent.click(await screen.findByRole('button', { name: /Apple/ }))
    fireEvent.submit(document.querySelector('form')!)
    expect(await screen.findByRole('status')).toHaveTextContent('결제 확인 중입니다.')
    expect(requestPayment).not.toHaveBeenCalled()
  })

  it('restores the cart after the app is reloaded', async () => {
    const api = await import('../api')
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    const firstRender = render(<App />)
    fireEvent.click(await screen.findByRole('button', { name: /Apple/ }))

    await waitFor(() => expect(screen.getByText('장바구니 1')).toBeInTheDocument())
    firstRender.unmount()
    render(<App />)

    expect(await screen.findByText('장바구니 1')).toBeInTheDocument()
    expect(screen.getAllByText('Apple')).toHaveLength(2)
    expect(screen.getByText('총 주문 금액')).toBeInTheDocument()
  })

  it('starts with an empty cart when saved cart data is invalid', async () => {
    const api = await import('../api')
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    localStorage.setItem('baro-user-id', userId)
    localStorage.setItem('baro-cart', '{invalid json')
    const { default: App } = await import('./App')

    render(<App />)

    expect(await screen.findByText('장바구니 0')).toBeInTheDocument()
    expect(screen.getByText('장바구니가 비어 있습니다.')).toBeInTheDocument()
  })

  it('shows the Toss error when requesting payment fails after creating the order', async () => {
    vi.stubEnv('VITE_TOSS_CLIENT_KEY', 'test_ck_account')
    const api = await import('../api')
    const toss = await import('@tosspayments/tosspayments-sdk')
    const alert = vi.spyOn(window, 'alert').mockImplementation(() => {})
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    vi.mocked(api.createOrder).mockResolvedValue({
        orderId: 'order-1', totalAmount: 5000, status: 'AWAITING_PAYMENT', items: [],
    })
    vi.mocked(toss.loadTossPayments).mockResolvedValue({
      payment: vi.fn(() => ({ requestPayment: vi.fn().mockRejectedValue(new Error('Toss request failed')) })),
    } as never)
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(await screen.findByRole('button', { name: /Apple/ }))
    fireEvent.submit(document.querySelector('form')!)

    await waitFor(() => expect(alert).toHaveBeenCalledWith('Toss request failed'))
    expect(api.createOrder).toHaveBeenCalledOnce()
  })

  it('opens an order detail dialog with recipient and shipping information', async () => {
    const api = await import('../api')
    const order = {
      orderId: 'order-1',
      totalAmount: 20000,
      status: 'CONFIRMED',
      createdAt: '2026-12-03T10:00:00',
      receiverName: 'Kim Buyer',
      phone: '010-1234-5678',
      email: 'buyer@example.com',
      zipCode: '12345',
      address: 'Seoul Mapo-gu',
      addressDetail: '101, 2F',
      deliveryMemo: 'Leave at the door',
      items: [{ productName: 'Apple', quantity: 2, unitPrice: 10000, totalPrice: 20000 }],
    }
    vi.mocked(api.fetchProducts).mockResolvedValue([])
    vi.mocked(api.fetchOrders).mockResolvedValue({ content: [order] })
    vi.mocked(api.fetchOrder).mockResolvedValue(order)
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(screen.getByRole('button', { name: '주문 내역' }))
    await waitFor(() => expect(api.fetchOrders).toHaveBeenCalledOnce())
    fireEvent.click(await screen.findByRole('button', { name: '상세' }))

    const dialog = await screen.findByRole('dialog', { name: '주문 상세' })
    expect(dialog).toHaveTextContent('Kim Buyer')
    expect(dialog).toHaveTextContent('010-1234-5678')
    expect(dialog).toHaveTextContent('buyer@example.com')
    expect(dialog).toHaveTextContent('12345')
    expect(dialog).toHaveTextContent('Seoul Mapo-gu 101, 2F')
    expect(dialog).toHaveTextContent('Leave at the door')
    expect(dialog).toHaveTextContent('Apple')
  })

  it.each([
    ['AWAITING_PAYMENT', '결제 대기'],
    ['REFUND_PENDING', '주문 실패 · 환불 처리 중'],
    ['REFUNDED', '주문 실패 · 환불 완료'],
    ['REFUND_FAILED', '주문 실패 · 환불 실패'],
  ])('shows the order status %s as %s', async (status, label) => {
    const api = await import('../api')
    vi.mocked(api.fetchProducts).mockResolvedValue([])
    vi.mocked(api.fetchOrders).mockResolvedValue({ content: [{
      orderId: 'order-awaiting-payment',
      totalAmount: 5000,
      status,
      items: [{ productName: 'Apple', quantity: 1, unitPrice: 5000, totalPrice: 5000 }],
    }] })
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(screen.getByRole('button', { name: '주문 내역' }))

    expect(await screen.findByText(label)).toBeInTheDocument()
    expect(screen.queryByText(status)).not.toBeInTheDocument()
  })

  it('shows cancellation progress after the order cancellation request is accepted', async () => {
    const api = await import('../api')
    const order = {
      orderId: 'order-1', totalAmount: 20000, status: 'CONFIRMED',
      items: [{ productName: 'Apple', quantity: 2, unitPrice: 10000, totalPrice: 20000 }],
    }
    vi.mocked(api.fetchProducts).mockResolvedValue([])
    vi.mocked(api.fetchOrders).mockResolvedValue({ content: [order] })
    vi.mocked(api.cancelOrder).mockResolvedValue({ ...order, status: 'CANCEL_PENDING' })
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(screen.getByRole('button', { name: '주문 내역' }))
    const cancelButton = await screen.findByRole('button', { name: '취소' })
    fireEvent.click(cancelButton)

    expect(await screen.findByRole('status')).toHaveTextContent('취소 요청을 접수했습니다')
    expect(await screen.findByText('취소 처리 중')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '취소' })).not.toBeInTheDocument()
  })

  it('shows cancellation errors in a separate browser alert', async () => {
    const api = await import('../api')
    const alert = vi.spyOn(window, 'alert').mockImplementation(() => {})
    vi.mocked(api.fetchProducts).mockResolvedValue([])
    vi.mocked(api.fetchOrders).mockResolvedValue({ content: [{
      orderId: 'order-1', totalAmount: 5000, status: 'CONFIRMED',
      items: [{ productName: 'Apple', quantity: 1, unitPrice: 5000, totalPrice: 5000 }],
    }] })
    vi.mocked(api.cancelOrder).mockRejectedValue(new Error('현재 주문 상태에서는 취소할 수 없습니다.'))
    localStorage.setItem('baro-user-id', userId)
    const { default: App } = await import('./App')

    render(<App />)
    fireEvent.click(screen.getByRole('button', { name: '주문 내역' }))
    fireEvent.click(await screen.findByRole('button', { name: '취소' }))

    await waitFor(() => expect(alert).toHaveBeenCalledWith('현재 주문 상태에서는 취소할 수 없습니다.'))
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('confirms a Toss success redirect once in React StrictMode', async () => {
    const api = await import('../api')
    vi.mocked(api.fetchProducts).mockResolvedValue([])
    vi.mocked(api.confirmPayment).mockResolvedValue({ status: 'CONFIRMED' })
    localStorage.setItem('baro-user-id', userId)
    window.history.replaceState({}, '', '/?paymentKey=payment-1&orderId=order-1&amount=5000')
    const { default: App } = await import('./App')

    render(<StrictMode><App /></StrictMode>)

    await waitFor(() => expect(api.confirmPayment).toHaveBeenCalledOnce())
    expect(api.confirmPayment).toHaveBeenCalledWith(userId, 'payment-1', 'order-1', 5000)
    expect(await screen.findByRole('status')).toHaveTextContent('결제가 완료됐습니다.')
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('does not report success or clear the cart while payment is pending', async () => {
    const api = await import('../api')
    const product = productFixture()[0]
    const savedCart = [{ product, inventory: product.inventories[0], quantity: 1 }]
    vi.mocked(api.fetchProducts).mockResolvedValue(productFixture())
    vi.mocked(api.confirmPayment).mockResolvedValue({ status: 'PENDING' })
    localStorage.setItem('baro-user-id', userId)
    localStorage.setItem('baro-cart', JSON.stringify(savedCart))
    window.history.replaceState({}, '', '/?paymentKey=payment-1&orderId=order-1&amount=5000')
    const { default: App } = await import('./App')

    render(<App />)

    expect(await screen.findByRole('status')).toHaveTextContent('결제 확인 중입니다.')
    expect(screen.queryByText('결제가 완료됐습니다.')).not.toBeInTheDocument()
    expect(screen.getByText('장바구니 1')).toBeInTheDocument()
    expect(JSON.parse(localStorage.getItem('baro-cart') ?? '[]')).toHaveLength(1)
  })

  it.each(['FAILED', 'REFUNDED'] as const)(
    'does not report success when payment status is %s', async status => {
      const api = await import('../api')
      const alert = vi.spyOn(window, 'alert').mockImplementation(() => {})
      vi.mocked(api.fetchProducts).mockResolvedValue([])
      vi.mocked(api.confirmPayment).mockResolvedValue({ status })
      localStorage.setItem('baro-user-id', userId)
      window.history.replaceState({}, '', '/?paymentKey=payment-1&orderId=order-1&amount=5000')
      const { default: App } = await import('./App')

      render(<App />)

      const expectedMessage = status === 'FAILED'
        ? '결제가 승인되지 않았습니다. 장바구니에서 다시 주문해 주세요.'
        : '결제가 취소 또는 환불되어 완료되지 않았습니다.'
      await waitFor(() => expect(alert).toHaveBeenCalledWith(expectedMessage))
      expect(screen.queryByText('결제가 완료됐습니다.')).not.toBeInTheDocument()
    },
  )

  it('explains when the payment confirmation service cannot be reached', async () => {
    const api = await import('../api')
    const alert = vi.spyOn(window, 'alert').mockImplementation(() => {})
    vi.mocked(api.fetchProducts).mockResolvedValue([])
    vi.mocked(api.confirmPayment).mockRejectedValue(new TypeError('Failed to fetch'))
    localStorage.setItem('baro-user-id', userId)
    window.history.replaceState({}, '', '/?paymentKey=payment-1&orderId=order-1&amount=5000')
    const { default: App } = await import('./App')

    render(<App />)

    await waitFor(() => expect(alert).toHaveBeenCalledWith('결제 서버에 연결할 수 없어 결제를 확인하지 못했습니다.'))
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })
})
