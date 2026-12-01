import { PaymentMethod } from '../../../shared/payment-methods';

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'CALL_CONFIRMED'
  | 'ON_HOLD'
  | 'IN_PRODUCTION'
  | 'PROCESSING'
  | 'SHIPPED'
  | 'OUT_FOR_DELIVERY'
  | 'DELIVERED'
  | 'CANCELLED'
  | 'RETURNED';

export type { PaymentMethod };

export type OrderTab = 'active' | 'history';

export type OrderType = 'SALE' | 'EXCHANGE';
export type DeliveryPaidBy = 'CUSTOMER' | 'EREZER';
export type ExchangeReason = 'WRONG_SIZE' | 'DEFECTIVE' | 'WRONG_ITEM_SENT' | 'CHANGED_MIND' | 'OTHER';
export type ReturnReason = 'REFUSED' | 'DID_NOT_LIKE' | 'WRONG_SIZE' | 'DEFECTIVE' | 'WRONG_ITEM_SENT' | 'DAMAGED_IN_DELIVERY' | 'OTHER';
export type ReturnKind = 'REFUSED' | 'AFTER_DELIVERY';

export interface OrderSummary {
  id: number;
  orderNumber: string;
  orderType: OrderType;
  customerName: string;
  customerPhone: string;
  total: number;
  /** Paid before delivery. */
  advance: number;
  /** Still to collect: total − advance. */
  due: number;
  paymentMethod: PaymentMethod;
  status: OrderStatus;
  createdAt: string;
  /** When the order was actually entered; never changes, unlike the order date. */
  enteredAt: string;
  /** To be delivered urgently; printed on the invoice. */
  urgent: boolean;
}

export interface OrderStats {
  total: number;
  pending: number;
  inTransit: number;
  delivered: number;
}

export interface UserRef {
  id: number;
  name: string;
}

export interface OrderImage {
  fileId: number;
  url: string;
  /** Printed under the image on the invoice. */
  description?: string | null;
}

/** Mirrors com.erezer.admin.order.OrderPlatform. */
export type OrderPlatform = 'FACEBOOK' | 'INSTAGRAM' | 'WHATSAPP' | 'TIKTOK' | 'WEBSITE' | 'PHONE' | 'SHOP' | 'OTHER';

export interface StaffOption {
  id: number;
  name: string;
}

/** The descriptions of some images, by file id, for saving. */
export function imageDescriptions(images: OrderImage[]): Record<number, string> {
  return Object.fromEntries(images.filter((i) => i.description?.trim()).map((i) => [i.fileId, i.description!.trim()]));
}

/** A product's discount: PERCENT (10 = 10% off) or FLAT (taka off the line). */
export type ItemDiscountType = 'PERCENT' | 'FLAT';

/** What a product line comes to: price × quantity, less its own discount (never below zero). */
export function lineAmounts(unitPrice: number, quantity: number, type: ItemDiscountType | null, value: number): {
  gross: number;
  discount: number;
  net: number;
} {
  const gross = Math.round(unitPrice * quantity * 100) / 100;
  const raw = !type || !(value > 0) ? 0 : type === 'PERCENT' ? (gross * Math.min(value, 100)) / 100 : value;
  const discount = Math.min(Math.round(raw * 100) / 100, gross);
  return { gross, discount, net: Math.round((gross - discount) * 100) / 100 };
}

export interface OrderItem {
  id: number;
  productName: string;
  productCode?: string | null;
  description?: string;
  color?: string;
  size?: string;
  unitPrice: number;
  quantity: number;
  /** After this product's own discount. */
  lineTotal: number;
  images: OrderImage[];
  discountType?: ItemDiscountType | null;
  discountValue?: number;
  /** Taka the product's discount takes off the line. */
  discountAmount?: number;
  /** Stock variant; its name is shown in `color`. */
  variantId?: number | null;
  /** The variant's size whose stock the item holds. */
  stockItemId?: number | null;
}

export interface StatusChange {
  fromStatus?: OrderStatus;
  toStatus: OrderStatus;
  note?: string;
  changedBy?: UserRef;
  changedAt: string;
}

export interface OrderNote {
  id: number;
  body: string;
  author?: UserRef;
  createdAt: string;
}

export interface OrderDetail {
  id: number;
  orderNumber: string;
  status: OrderStatus;
  paymentMethod: PaymentMethod;
  /** Who took the order; empty on older orders. */
  acceptedBy?: StaffOption | null;
  /** Where the order came from; empty on older orders. */
  platform?: OrderPlatform | null;
  /** A typed name, for someone who isn't on the staff list. */
  acceptedByOther?: string | null;
  /** What "Other" means for this order's platform. */
  platformOther?: string | null;
  urgent: boolean;
  customer: { name: string; phone: string; email?: string; address: string };
  items: OrderItem[];
  subtotal: number;
  discount: number;
  deliveryCharge: number;
  total: number;
  advance: number;
  due: number;
  returnDeliveryCharge: number;
  courier?: string;
  trackingNumber?: string;
  createdBy?: UserRef;
  createdAt: string;
  updatedAt: string;
  version: number;
  editable: boolean;
  allowedNextStatuses: OrderStatus[];
  history: StatusChange[];
  notes: OrderNote[];
  orderType: OrderType;
  /** Present on exchange orders. */
  exchange?: ExchangeInfo;
  /** Exchanges made for this order. */
  exchanges: ExchangeRef[];
  /** Internal: what the courier is paid. Never on the invoice. */
  courierCost: CourierCost;
  /** The viewer may move this order to any status (allowedNextStatuses then lists every other status). */
  freeStatusChange: boolean;
  /** Returns of this order, newest first (cancelled ones marked inactive). */
  returns: ReturnView[];
  /** Delivered, with some products sent back. */
  partlyReturned: boolean;
  /** When it was delivered; absent if never delivered. */
  deliveredAt?: string;
}

export interface ReturnedLine {
  productName: string;
  productCode?: string;
  color?: string;
  size?: string;
  quantity: number;
  unitCredit: number;
  credit: number;
}

export interface ReturnView {
  id: number;
  kind: ReturnKind;
  reason: ReturnReason;
  reasonLabel: string;
  returnCharge: number;
  paidBy: DeliveryPaidBy;
  itemsValue: number;
  refundAmount: number;
  restock: boolean;
  note?: string;
  createdBy?: UserRef;
  createdAt: string;
  active: boolean;
  items: ReturnedLine[];
}

export interface ReturnableItem {
  id: number;
  productName: string;
  productCode?: string;
  color?: string;
  size?: string;
  unitPrice: number;
  unitCredit: number;
  quantity: number;
  alreadyReturned: number;
  alreadyExchanged: number;
  remaining: number;
  images: OrderImage[];
}

export interface ReturnOptions {
  orderId: number;
  orderNumber: string;
  customer: { name: string; phone: string; email?: string; address: string };
  deliveredAt: string;
  deliveryCharge: number;
  items: ReturnableItem[];
  returns: ReturnView[];
}

export interface ReturnRequest {
  items: { orderItemId: number; quantity: number }[];
  reason: ReturnReason;
  paidBy: DeliveryPaidBy;
  returnCharge: number;
  note: string | null;
}

export interface CourierCost {
  /** False until the parcel is shipped. */
  applicable: boolean;
  /** The courier's real charge when known (Steadfast or staff); null = unknown. */
  courierCharge: number | null;
  returnDeliveryCharge: number;
  total: number | null;
  /** True when the delivery charge stands in for the unknown real charge. */
  estimated: boolean;
  /** Returned without being delivered: the charge covers both ways. */
  refused: boolean;
}

export interface ExchangeInfo {
  ofOrderId: number;
  ofOrderNumber: string;
  reason: ExchangeReason;
  reasonLabel: string;
  deliveryPaidBy: DeliveryPaidBy;
  credit: number;
  priceDifference: number;
  refund: boolean;
  refundAmount: number;
  returnedItems: { productName: string; productCode: string; color?: string; size?: string; quantity: number; unitCredit: number; credit: number }[];
}

export interface ExchangeRef {
  id: number;
  orderNumber: string;
  status: OrderStatus;
  createdAt: string;
}

export interface ExchangeCandidate {
  id: number;
  orderNumber: string;
  customerName: string;
  customerPhone: string;
  total: number;
  deliveredAt: string;
}

export interface ExchangeableItem {
  id: number;
  productName: string;
  productCode?: string | null;
  description?: string;
  color?: string;
  size?: string;
  unitPrice: number;
  unitCredit: number;
  quantity: number;
  alreadyExchanged: number;
  remaining: number;
  images: OrderImage[];
  variantId?: number | null;
  stockItemId?: number | null;
}

export interface ExchangeOptions {
  orderId: number;
  orderNumber: string;
  customer: { name: string; phone: string; email?: string; address: string };
  deliveredAt: string;
  defaultDeliveryCharge: number;
  items: ExchangeableItem[];
  exchanges: ExchangeRef[];
}

export interface ExchangeRequest {
  items: { originalItemId: number; quantity: number; replacement: OrderItemRequest }[];
  reason: ExchangeReason;
  deliveryPaidBy: DeliveryPaidBy;
  deliveryCharge: number;
  refund: boolean;
  note: string | null;
  /** Optional; generated when null. */
  orderNumber: string | null;
}

export interface OrderItemRequest {
  productName: string;
  productCode: string | null;
  description: string | null;
  color: string | null;
  size: string | null;
  unitPrice: number;
  quantity: number;
  imageIds: number[];
  /** A description for each image, by file id. */
  imageDescriptions: Record<number, string>;
  /** Stock variant picked from the list (its name goes in `color`). */
  variantId?: number | null;
  /** The variant's size (its name goes in `size`). */
  stockItemId?: number | null;
  /** This product's own discount: a percentage, or taka off the whole line. */
  discountType: ItemDiscountType | null;
  discountValue: number;
}

export interface OrderRequest {
  orderNumber: string | null;
  paymentMethod: PaymentMethod;
  customer: { name: string; phone: string; email: string | null; address: string };
  deliveryCharge: number;
  discount: number;
  items: OrderItemRequest[];
  version?: number;
  /** Optional: paid before delivery. */
  advance: number;
  /** The order date (ISO); only sent by users allowed to choose it. */
  orderedAt?: string | null;
  acceptedBy: number | null;
  platform: OrderPlatform | null;
  acceptedByOther: string | null;
  platformOther: string | null;
  urgent: boolean;
}

export interface StatusChangeRequest {
  status: OrderStatus;
  courier?: string | null;
  trackingNumber?: string | null;
  note?: string | null;
  returnDeliveryCharge?: number | null;
  /** When returning: who pays the return charge. */
  returnPaidBy?: DeliveryPaidBy | null;
  returnReason?: ReturnReason | null;
}

/** Every order matching the filters; cancelled ones are counted but left out of the amounts. */
export interface OrderTotals {
  orders: number;
  cancelled: number;
  total: number;
  advance: number;
  due: number;
}

export interface OrderQuery {
  tab: OrderTab;
  q?: string;
  status?: OrderStatus;
  paymentMethod?: PaymentMethod;
  type?: OrderType;
  /** ADVANCE: an advance was paid; DUE: something is still to collect. */
  balance?: 'ADVANCE' | 'DUE';
  from?: string;
  to?: string;
  /** e.g. "entered,desc"; empty is newest order date first. */
  sort?: string;
  /** Which date from / to read: the order date (default) or when the order was entered. */
  dateBy?: 'ORDER' | 'ENTRY';
  /** "true": only urgent orders; "false": only the others. */
  urgent?: 'true' | 'false';
  page: number;
  size: number;
}

export interface UploadedFile {
  id: number;
  url: string;
  contentType: string;
  sizeBytes: number;
}
