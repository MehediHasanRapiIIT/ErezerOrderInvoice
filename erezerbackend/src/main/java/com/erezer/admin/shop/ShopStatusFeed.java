package com.erezer.admin.shop;

import com.erezer.admin.common.error.ApiException;
import com.erezer.admin.notification.NotificationAction;
import com.erezer.admin.notification.NotificationService;
import com.erezer.admin.order.OrderService;
import com.erezer.admin.order.OrderService.ShopCancel;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The other direction: what happened here to the shop's orders. The shop asks for status changes after the last one it
 * saw ({@link #changesAfter}) and applies them to its own orders; a customer who cancels on the website is passed on
 * here ({@link #cancel}). Only orders the shop sent (made by the "Erezer website" account) are ever shown or touched.
 */
@Service
public class ShopStatusFeed {

    private static final Logger log = LoggerFactory.getLogger(ShopStatusFeed.class);
    static final int MAX_PER_PAGE = 200;

    private final JdbcClient jdbc;
    private final ShopConnectionService connection;
    private final OrderService orders;
    private final NotificationService notifications;

    ShopStatusFeed(JdbcClient jdbc, ShopConnectionService connection, OrderService orders, NotificationService notifications) {
        this.jdbc = jdbc;
        this.connection = connection;
        this.orders = orders;
        this.notifications = notifications;
    }

    /**
     * One timeline entry of a shop order.
     *
     * @param id            grows with every change; the shop asks for those after the last id it has
     * @param changedByName who changed it here ("Steadfast" for the courier), null when unknown
     * @param courier       the order's courier and tracking number now, for a change to Shipped
     */
    public record StatusChange(long id, String orderNumber, String fromStatus, String toStatus, String note,
            String changedByName, Instant changedAt, String courier, String trackingNumber, String currentStatus) {
    }

    /** A page of changes; {@code more} says another page is waiting. */
    public record Page(List<StatusChange> changes, boolean more) {
    }

    public record CancelResult(String orderNumber, ShopCancel outcome, String status) {
    }

    public Page changesAfter(long after, int limit) {
        int size = Math.max(1, Math.min(limit, MAX_PER_PAGE));
        List<StatusChange> rows = jdbc.sql("""
                        select h.id, o.order_number, h.from_status, h.to_status, h.note,
                               case when h.changed_by is null then 'Steadfast' else u.full_name end as changed_by_name,
                               h.changed_at, o.courier, o.tracking_number, o.status
                        from order_status_history h
                        join orders o on o.id = h.order_id
                        left join users u on u.id = h.changed_by
                        where h.id > :after and o.created_by = :shop and o.deleted_at is null
                        order by h.id
                        limit :limit""")
                .param("after", Math.max(0, after))
                .param("shop", connection.systemUserId())
                .param("limit", size + 1)
                .query((rs, i) -> new StatusChange(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(), rs.getString(8), rs.getString(9),
                        rs.getString(10)))
                .list();
        boolean more = rows.size() > size;
        return new Page(more ? rows.subList(0, size) : rows, more);
    }

    /** The customer cancelled order {@code number} on the website. */
    public CancelResult cancel(String number, String reason) {
        long shop = connection.systemUserId();
        Optional<Long> id = jdbc.sql("""
                        select id from orders where lower(order_number) = lower(:number) and created_by = :shop
                        and deleted_at is null""")
                .param("number", number.trim()).param("shop", shop).query(Long.class).optional();
        if (id.isEmpty()) {
            throw ApiException.notFound("Order", number);
        }
        ShopCancel outcome = orders.cancelFromShop(id.get(), reason, shop);
        String status = jdbc.sql("select status from orders where id = :id").param("id", id.get()).query(String.class).single();
        try {
            if (outcome == ShopCancel.CANCELLED) {
                notifications.record(NotificationAction.SHOP_ORDER_CANCELLED, shop, id.get(), null, reason);
            } else if (outcome == ShopCancel.TOO_LATE) {
                notifications.record(NotificationAction.SHOP_CANCEL_TOO_LATE, shop, id.get(), null, "Stop the parcel if you can");
            }
        } catch (RuntimeException e) {
            // The cancellation stands even if a phone couldn't be told.
            log.warn("Shop cancel of {}: notification not sent ({})", number, e.getMessage());
        }
        return new CancelResult(number, outcome, status);
    }
}
