package com.erezer.admin.shop;

import com.erezer.admin.order.Order;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Orders the Erezer shop sent can be changed (customer, products, money) only until they are shipped: after that the
 * parcel is with the courier, and the shop and this panel must agree on what is in it.
 */
@Component
public class ShopEditRule {

    private final JdbcClient jdbc;
    private volatile Long shopUserId;

    ShopEditRule(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The "Erezer website" account the shop's orders are made by, if it exists yet. */
    public Optional<Long> shopUserId() {
        Long known = shopUserId;
        if (known != null) {
            return Optional.of(known);
        }
        Optional<Long> found = jdbc.sql("select id from users where lower(email) = :email")
                .param("email", ShopConnectionService.SYSTEM_EMAIL).query(Long.class).optional();
        found.ifPresent(id -> shopUserId = id);
        return found;
    }

    /** Made by the shop (sent from the Erezer website's admin). */
    public boolean isShopOrder(Order order) {
        return order.getCreatedBy() != null && shopUserId().map(id -> Objects.equals(id, order.getCreatedBy())).orElse(false);
    }

    /** A shop order that is shipped (or beyond): no more changes to it, here or from the shop. */
    public boolean editingClosed(Order order) {
        return isShopOrder(order) && order.getStatus().isDispatched();
    }
}
