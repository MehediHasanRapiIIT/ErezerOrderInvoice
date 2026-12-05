package com.erezer.admin.shop;

import com.erezer.admin.order.OrderEditedEvent;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Notes each staff edit of a shop order, so the shop can bring its copy up to date. An edit the shop made itself (as
 * the "Erezer website" account) is not noted: it already has it.
 */
@Component
class ShopEditRecorder {

    private final JdbcClient jdbc;
    private final ShopEditRule rule;
    private final Clock clock;

    ShopEditRecorder(JdbcClient jdbc, ShopEditRule rule, Clock clock) {
        this.jdbc = jdbc;
        this.rule = rule;
        this.clock = clock;
    }

    @EventListener
    void onEdited(OrderEditedEvent event) {
        Optional<Long> shop = rule.shopUserId();
        if (shop.isEmpty() || Objects.equals(shop.get(), event.userId())) {
            return;
        }
        Long createdBy = jdbc.sql("select created_by from orders where id = :id").param("id", event.orderId())
                .query(Long.class).optional().orElse(null);
        if (!Objects.equals(createdBy, shop.get())) {
            return;
        }
        jdbc.sql("insert into shop_order_edits (order_id, edited_by, edited_at) values (:order, :by, :at)")
                .param("order", event.orderId()).param("by", event.userId())
                .param("at", java.sql.Timestamp.from(clock.instant())).update();
    }
}
