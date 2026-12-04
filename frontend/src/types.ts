export type ApiResponse<T> = { status: number; data: T; message: string | null }

export type PaymentConfirmation = {
  status: 'PENDING' | 'CONFIRMED' | 'FAILED' | 'REFUNDED'
}

export type Product = {
  productId: string
  name: string
  categoryCode: string
  sellerId: string
  price: number
  inventories: Inventory[]
}

export type Inventory = {
  inventoryId: string
  quantity: number
  reservedQuantity: number
  availableQuantity: number
  unit: number
}

export type CartLine = { product: Product; inventory: Inventory; quantity: number }

export type Order = {
  orderId: string
  totalAmount: number
  status: string
  createdAt?: string
  receiverName?: string
  phone?: string
  email?: string
  zipCode?: string
  address?: string
  addressDetail?: string
  deliveryMemo?: string | null
  items: { productName: string; quantity: number; unitPrice: number; totalPrice: number }[]
}
