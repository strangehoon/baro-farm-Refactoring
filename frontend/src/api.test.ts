import { afterEach, describe, expect, it, vi } from 'vitest'
import { fetchProducts } from './api'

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
