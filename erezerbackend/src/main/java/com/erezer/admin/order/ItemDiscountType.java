package com.erezer.admin.order;

/** How a product line's discount is given. */
public enum ItemDiscountType {
    /** A share of the line: 10 means 10% off. */
    PERCENT,
    /** An amount off the whole line, in taka. */
    FLAT
}
