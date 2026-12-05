package com.erezer.admin.shop;

import com.erezer.admin.common.error.ApiException;
import com.erezer.admin.file.FileService;
import com.erezer.admin.file.StoredFile;
import com.erezer.admin.order.ItemDiscountType;
import com.erezer.admin.order.Order;
import com.erezer.admin.order.OrderItem;
import com.erezer.admin.order.OrderItemImage;
import com.erezer.admin.order.OrderRepository;
import com.erezer.admin.order.OrderService;
import com.erezer.admin.order.OrderStatus;
import com.erezer.admin.order.dto.OrderDtos.CustomerRequest;
import com.erezer.admin.order.dto.OrderDtos.OrderItemRequest;
import com.erezer.admin.order.dto.OrderDtos.OrderRequest;
import com.erezer.admin.shop.ShopDtos.Outcome;
import com.erezer.admin.shop.ShopDtos.ShopItem;
import com.erezer.admin.shop.ShopDtos.ShopOrder;
import com.erezer.admin.shop.ShopDtos.ShopOrderResult;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Changes to the shop's orders, both ways, while they are not yet shipped:
 * <ul>
 * <li>{@link #update}: staff changed the order in the shop (or the customer changed their phone or address there).
 * The order here takes the shop's customer, products, delivery charge and discount. A product that is the same as
 * before (same code, size and colour) keeps its photos, its stock link and its own discount here.</li>
 * <li>{@link #editsAfter}: staff changed a shop order here; the shop reads what the order looks like now.</li>
 * </ul>
 */
@Service
public class ShopOrderEdits {

    private static final Logger log = LoggerFactory.getLogger(ShopOrderEdits.class);
    static final int MAX_PER_PAGE = 100;

    private final JdbcClient jdbc;
    private final OrderRepository orderRepository;
    private final OrderService orders;
    private final FileService files;
    private final ShopEditRule rule;
    private final ShopConnectionService connection;
    private final TransactionTemplate readOnly;

    ShopOrderEdits(JdbcClient jdbc, OrderRepository orderRepository, OrderService orders, FileService files, ShopEditRule rule,
            ShopConnectionService connection, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.orderRepository = orderRepository;
        this.orders = orders;
        this.files = files;
        this.rule = rule;
        this.connection = connection;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
    }

    // ── what the shop reads ────────────────────────────────────────────────

    /** A shop order as it is now, after a staff edit here. {@code discount} includes each product's own discount. */
    public record OrderEdit(long id, String orderNumber, String editedByName, Instant editedAt, String status,
            Customer customer, BigDecimal deliveryCharge, BigDecimal discount, List<Item> items) {
    }

    public record Customer(String name, String phone, String email, String address) {
    }

    public record Item(String productName, String productCode, String color, String size, BigDecimal unitPrice, int quantity) {
    }

    public record Page(List<OrderEdit> edits, boolean more) {
    }

    public Page editsAfter(long after, int limit) {
        int size = Math.max(1, Math.min(limit, MAX_PER_PAGE));
        record Row(long id, long orderId, String editedBy, Instant at) {
        }
        List<Row> rows = jdbc.sql("""
                        select e.id, e.order_id, u.full_name, e.edited_at
                        from shop_order_edits e left join users u on u.id = e.edited_by
                        where e.id > :after order by e.id limit :limit""")
                .param("after", Math.max(0, after)).param("limit", size + 1)
                .query((rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getTimestamp(4).toInstant()))
                .list();
        boolean more = rows.size() > size;
        List<OrderEdit> edits = readOnly.execute(tx -> (more ? rows.subList(0, size) : rows).stream()
                .map(r -> orderRepository.findById(r.orderId())
                        .filter(o -> !o.isDeleted())
                        .map(o -> snapshot(r.id(), r.editedBy(), r.at(), o))
                        .orElse(null))
                .filter(e -> e != null)
                .toList());
        return new Page(edits, more);
    }

    private static OrderEdit snapshot(long id, String editedBy, Instant at, Order o) {
        BigDecimal lineDiscounts = o.getItems().stream().map(i -> nz(i.getDiscountAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Item> items = o.getItems().stream()
                .map(i -> new Item(i.getProductName(), i.getProductCode(), i.getColor(), i.getSize(), i.getUnitPrice(), i.getQuantity()))
                .toList();
        return new OrderEdit(id, o.getOrderNumber(), editedBy, at, o.getStatus().name(),
                new Customer(o.getCustomerName(), o.getCustomerPhone(), o.getCustomerEmail(), o.getCustomerAddress()),
                o.getDeliveryCharge(), nz(o.getDiscount()).add(lineDiscounts), items);
    }

    // ── the shop's changes ─────────────────────────────────────────────────

    /** What this order's products are now, by code + size + colour, so unchanged ones keep what was added here. */
    private record Existing(long id, OrderStatus status, long version, boolean shopOrder, boolean closed,
            com.erezer.admin.order.PaymentMethod paymentMethod, BigDecimal advance, Map<String, Line> lines) {
    }

    private record Line(List<Long> imageIds, Map<Long, String> descriptions, Long variantId, Long stockItemId,
            ItemDiscountType discountType, BigDecimal discountValue) {
    }

    /** @param photos each product line's photos, by its position in {@code order.items()}; only new products use them */
    public ShopOrderResult update(String number, ShopOrder order, Map<Integer, List<MultipartFile>> photos) {
        long userId = connection.systemUserId();
        var before = SecurityContextHolder.getContext();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("shop-connection").header("alg", "none")
                .subject(Long.toString(userId)).build(), List.of()));
        SecurityContextHolder.setContext(context);
        try {
            return updateAs(number, order, photos, userId);
        } finally {
            SecurityContextHolder.setContext(before);
        }
    }

    private ShopOrderResult updateAs(String number, ShopOrder order, Map<Integer, List<MultipartFile>> photos, long userId) {
        Optional<Long> id = jdbc.sql("select id from orders where lower(order_number) = lower(:number) and deleted_at is null")
                .param("number", number.trim()).query(Long.class).optional();
        if (id.isEmpty()) {
            throw ApiException.notFound("Order", number);
        }
        Existing now = readOnly.execute(tx -> {
            Order o = orderRepository.findById(id.get()).orElseThrow();
            Map<String, Line> lines = new LinkedHashMap<>();
            for (OrderItem item : o.getItems()) {
                List<OrderItemImage> images = item.getImages();
                Map<Long, String> descriptions = new LinkedHashMap<>();
                images.forEach(img -> {
                    if (img.getDescription() != null) descriptions.put(img.getFile().getId(), img.getDescription());
                });
                lines.putIfAbsent(key(item.getProductCode(), item.getSize(), item.getColor(), item.getProductName()),
                        new Line(images.stream().map(img -> img.getFile().getId()).toList(), descriptions,
                                item.getVariantId(), item.getStockItemId(), item.getDiscountType(), item.getDiscountValue()));
            }
            return new Existing(o.getId(), o.getStatus(), o.getVersion(), rule.isShopOrder(o), rule.editingClosed(o),
                    o.getPaymentMethod(), o.getAdvanceAmount(), lines);
        });
        if (!now.shopOrder()) {
            return refused(number, now.id(), "This order wasn't sent by the shop, so the shop can't change it.");
        }
        if (now.closed() || now.status().isFinished()) {
            return refused(number, now.id(), "In Erezer Invoice it is already " + now.status().label().toLowerCase(Locale.ROOT)
                    + ", so it can no longer be changed.");
        }

        int missing = 0;
        BigDecimal keptLineDiscounts = BigDecimal.ZERO;
        List<OrderItemRequest> items = new ArrayList<>();
        for (int i = 0; i < order.items().size(); i++) {
            ShopItem item = order.items().get(i);
            Line kept = now.lines().get(key(item.productCode(), item.size(), item.color(), item.productName()));
            List<Long> imageIds = new ArrayList<>();
            Map<Long, String> descriptions = new HashMap<>();
            if (kept != null) {
                imageIds.addAll(kept.imageIds());
                descriptions.putAll(kept.descriptions());
                keptLineDiscounts = keptLineDiscounts.add(lineDiscount(kept, item));
            } else {
                for (MultipartFile photo : photos.getOrDefault(i, List.of()).stream().limit(FileService.MAX_FILES_PER_UPLOAD).toList()) {
                    try {
                        StoredFile stored = files.uploadImages(List.of(photo), userId).getFirst();
                        imageIds.add(stored.getId());
                        if (item.imageDescription() != null && !item.imageDescription().isBlank()) {
                            descriptions.put(stored.getId(), item.imageDescription().trim());
                        }
                    } catch (ApiException e) {
                        missing++;
                    }
                }
            }
            items.add(new OrderItemRequest(item.productName().trim(), item.productCode(), item.description(), item.color(),
                    item.size(), item.unitPrice(), item.quantity(), imageIds,
                    kept == null ? null : kept.variantId(), kept == null ? null : kept.stockItemId(), descriptions,
                    kept == null ? null : kept.discountType(), kept == null ? null : kept.discountValue()));
        }
        // The shop's discount already holds each product's own discount from here (it has no such thing itself).
        BigDecimal discount = nz(order.discount()).subtract(keptLineDiscounts).max(BigDecimal.ZERO);
        CustomerRequest customer = order.customer();
        OrderRequest request = new OrderRequest(number, now.paymentMethod(), customer, order.deliveryCharge(), discount, items,
                now.version(), now.advance(), null, null, null, null, null, null);
        try {
            orders.update(now.id(), request, userId, false);
            log.info("Shop order {} updated from the shop", number);
            return new ShopOrderResult(number, Outcome.UPDATED, now.id(), null, missing);
        } catch (ApiException e) {
            return refused(number, now.id(), e.getMessage());
        }
    }

    private static ShopOrderResult refused(String number, long id, String message) {
        return new ShopOrderResult(number, Outcome.FAILED, id, message, 0);
    }

    /** What a kept product's own discount takes off at the shop's quantity and price. */
    private static BigDecimal lineDiscount(Line kept, ShopItem item) {
        if (kept.discountType() == null || kept.discountValue() == null) return BigDecimal.ZERO;
        BigDecimal gross = item.unitPrice().multiply(BigDecimal.valueOf(item.quantity()));
        BigDecimal off = kept.discountType() == ItemDiscountType.PERCENT
                ? gross.multiply(kept.discountValue()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                : kept.discountValue();
        return off.min(gross);
    }

    /** The same product: same code, size and colour (or, without a code, the same name). */
    static String key(String code, String size, String color, String name) {
        String c = norm(code);
        return (c.isEmpty() ? "name:" + norm(name) : c) + "|" + norm(size) + "|" + norm(color);
    }

    private static String norm(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
