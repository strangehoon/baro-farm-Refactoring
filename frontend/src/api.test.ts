import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { confirmPayment, createOrder, fetchProducts, isConfirmationPending } from './api'

describe('fetchProducts', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('상품과 재고 목록을 반환한다', async () => {
    const products = [{ productId: 'product-1', name: '사과', price: 5000, inventories: [] }]
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({
      ok: true,
      json: async () => ({ status: 200, data: products }),
    }))

    await expect(fetchProducts()).resolves.toEqual(products)
  })

  it('API 오류 메시지를 호출자에게 전달한다', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({
      ok: false,
      json: async () => ({ status: 500, data: null, message: '상품 조회 실패' }),
    }))

    await expect(fetchProducts()).rejects.toThrow('상품 조회 실패')
  })
})

describe('결제창 재진입', () => {
  const user = 'buyer'
  const cart = { quantity: 1 }
  const fetchMock = vi.fn<typeof fetch>()
  function reply(data: unknown) {
    return Response.json({ status: 200, data })
  }
  beforeEach(async () => {
    sessionStorage.clear()
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    const { webcrypto } = await vi.importActual<{ webcrypto: Crypto }>('node:crypto')
    vi.stubGlobal('crypto', webcrypto)
  })
  afterEach(() => vi.unstubAllGlobals())

  function requestKey(index: number) {
    return new Headers(fetchMock.mock.calls[index][1]?.headers).get('Idempotency-Key')
  }

  it.each([404, 409])('재고 예약이 %i로 거절되면 다음 주문은 새 키를 사용한다', async status => {
    fetchMock.mockResolvedValueOnce(Response.json({ status, message: '예약 실패' }, { status }))
      .mockResolvedValueOnce(reply({ orderId: 'B', status: 'AWAITING_PAYMENT' }))

    await expect(createOrder(user, cart)).rejects.toThrow('예약 실패')
    await createOrder(user, cart)

    expect(requestKey(0)).toBeTruthy()
    expect(requestKey(1)).toBeTruthy()
    expect(requestKey(1)).not.toBe(requestKey(0))
  })

  it.each(['응답 유실', '서버 오류'])('%s로 주문 결과가 불확실하면 같은 키로 재시도한다', async reason => {
    if (reason === '응답 유실') fetchMock.mockRejectedValueOnce(new TypeError(reason))
    else fetchMock.mockResolvedValueOnce(Response.json({ status: 500, message: reason }, { status: 500 }))
    fetchMock.mockResolvedValueOnce(reply({ orderId: 'A', status: 'AWAITING_PAYMENT' }))

    await expect(createOrder(user, cart)).rejects.toThrow(reason)
    await createOrder(user, cart)

    expect(requestKey(0)).toBeTruthy()
    expect(requestKey(1)).toBe(requestKey(0))
  })

  it('기존 주문 조회가 실패해도 새 주문을 생성하지 않는다', async () => {
    const order = { orderId: 'A', status: 'AWAITING_PAYMENT' }
    fetchMock.mockResolvedValueOnce(reply(order))
      .mockResolvedValueOnce(Response.json({ status: 404, message: '조회 실패' }, { status: 404 }))
      .mockResolvedValueOnce(reply(order))

    await createOrder(user, cart)
    await expect(createOrder(user, cart)).rejects.toThrow('조회 실패')
    await createOrder(user, cart)

    expect(fetchMock.mock.calls[2][0]).toMatch(/\/orders\/A$/)
  })

  it('같은 구매는 기존 주문을 조회하고 만료 후 다음 클릭에서 새 주문을 만든다', async () => {
    const order = { orderId: 'A', status: 'AWAITING_PAYMENT' }
    fetchMock.mockResolvedValueOnce(reply(order)).mockResolvedValueOnce(reply(order))
      .mockResolvedValueOnce(reply({ ...order, status: 'EXPIRED' }))
      .mockResolvedValueOnce(reply({ ...order, orderId: 'B' }))
    expect((await createOrder(user, cart)).orderId).toBe('A')
    expect((await createOrder(user, cart)).orderId).toBe('A')
    expect((await createOrder(user, cart)).status).toBe('EXPIRED')
    expect((await createOrder(user, cart)).orderId).toBe('B')
    expect(fetchMock.mock.calls.map(([, options]) => options?.method ?? 'GET'))
      .toEqual(['POST', 'GET', 'GET', 'POST'])
    expect(fetchMock.mock.calls[1][0]).toMatch(/\/orders\/A$/)
    expect(fetchMock.mock.calls[3][1]?.headers).not.toEqual(fetchMock.mock.calls[0][1]?.headers)
  })

  it('승인 거절 후 동일한 장바구니로 주문하면 새 키를 발급한다', async () => {
    fetchMock.mockResolvedValueOnce(reply({ orderId: 'A', status: 'AWAITING_PAYMENT' }))
      .mockResolvedValueOnce(reply({ status: 'FAILED' }))
      .mockResolvedValueOnce(reply({ orderId: 'B', status: 'AWAITING_PAYMENT' }))

    await createOrder(user, cart)
    await confirmPayment(user, 'key', 'A', 5000)
    expect(isConfirmationPending(user, 'A')).toBe(false)
    expect((await createOrder(user, cart)).orderId).toBe('B')
    expect(requestKey(2)).toBeTruthy()
    expect(requestKey(2)).not.toBe(requestKey(0))
  })

  it('승인 결과가 불확실하면 기존 주문을 유지하고 복구 후 실패가 확인돼야 새 주문을 만든다', async () => {
    const order = { orderId: 'A', status: 'AWAITING_PAYMENT' }
    fetchMock.mockResolvedValueOnce(reply(order))
      .mockResolvedValueOnce(reply({ status: 'PENDING' }))
      .mockResolvedValueOnce(reply(order))
      .mockResolvedValueOnce(reply({ ...order, status: 'FAILED' }))
      .mockResolvedValueOnce(reply({ ...order, orderId: 'B' }))

    await createOrder(user, cart)
    await confirmPayment(user, 'key', 'A', 5000)
    expect((await createOrder(user, cart)).orderId).toBe('A')
    expect(isConfirmationPending(user, 'A')).toBe(true)
    expect((await createOrder(user, cart)).orderId).toBe('B')
    expect(isConfirmationPending(user, 'A')).toBe(false)
    expect(requestKey(4)).toBeTruthy()
    expect(requestKey(4)).not.toBe(requestKey(0))
  })

  it('승인 확인 중인 주문을 기억하고 뒤늦은 승인 응답이 새 구매를 지우지 않는다', async () => {
    const order = { orderId: 'A', status: 'AWAITING_PAYMENT' }
    fetchMock.mockResolvedValueOnce(reply(order)).mockRejectedValueOnce(new TypeError('offline'))
    await createOrder(user, cart)
    await expect(confirmPayment(user, 'key', 'A', 5000)).rejects.toThrow('offline')
    expect(isConfirmationPending(user, 'A')).toBe(true)
    const changed = { quantity: 2 }
    const nextOrder = { ...order, orderId: 'B' }
    fetchMock.mockResolvedValueOnce(reply(nextOrder)).mockResolvedValueOnce(reply({ status: 'CONFIRMED' }))
      .mockResolvedValueOnce(reply(nextOrder))
    await createOrder(user, changed)
    await confirmPayment(user, 'key', 'A', 5000)
    expect(isConfirmationPending(user, 'A')).toBe(false)
    await createOrder(user, changed)
    expect(fetchMock.mock.calls.at(-1)?.[0]).toMatch(/\/orders\/B$/)
  })
})
