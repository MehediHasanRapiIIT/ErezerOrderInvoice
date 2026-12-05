package com.erezer.admin.order;

/** An order was edited (customer, products, payment or delivery details) by {@code userId}. */
public record OrderEditedEvent(long orderId, long userId) {
}
