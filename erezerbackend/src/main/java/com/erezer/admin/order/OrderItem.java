package com.erezer.admin.order;

import com.erezer.admin.common.error.ApiException;
import com.erezer.admin.file.StoredFile;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@Entity
@Table(name = "order_items")
public class OrderItem {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "product_name", nullable = false, length = 160)
    private String productName;

    @Column(name = "product_code", length = 60)
    private String productCode;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "color", length = 60)
    private String color;

    @Column(name = "size", length = 30)
    private String size;

    /** The stock variant picked for this item; its name is kept in {@code color}. Null = not tracked in stock. */
    @Column(name = "variant_id")
    private Long variantId;

    /** The variant + size whose stock this item holds; null = not tracked in stock. */
    @Column(name = "stock_item_id")
    private Long stockItemId;

    @Column(name = "unit_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "quantity", nullable = false)
    private int quantity;

    /** The amount after this line's own discount (the order's discount comes off the subtotal later). */
    @Column(name = "line_total", nullable = false, precision = 12, scale = 2)
    private BigDecimal lineTotal;

    /** This line's discount: none, a percentage, or a flat amount off the whole line. */
    @Enumerated(EnumType.STRING)
    @Column(name = "discount_type", length = 10)
    private ItemDiscountType discountType;

    /** 10 for 10%, or the taka off; 0 without a discount. */
    @Column(name = "discount_value", nullable = false, precision = 12, scale = 2)
    private BigDecimal discountValue = BigDecimal.ZERO;

    /** The taka the discount takes off the line. */
    @Column(name = "discount_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @OneToMany(mappedBy = "item", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position")
    private List<OrderItemImage> images = new ArrayList<>();

    protected OrderItem() {
        // for JPA
    }

    OrderItem(String productName, String productCode, String description, String color, String size,
            BigDecimal unitPrice, int quantity, ItemDiscountType discountType, BigDecimal discountValue,
            List<StoredFile> imageFiles, Map<Long, String> imageDescriptions) {
        this.productName = productName;
        this.productCode = productCode;
        this.description = description;
        this.color = color;
        this.size = size;
        this.unitPrice = Order.money(unitPrice);
        this.quantity = quantity;
        BigDecimal gross = Order.money(this.unitPrice.multiply(BigDecimal.valueOf(quantity)));
        BigDecimal value = Order.money(discountValue);
        if (discountType == null || value.signum() == 0) {
            this.discountType = null;
            this.discountValue = BigDecimal.ZERO;
            this.discountAmount = BigDecimal.ZERO;
        } else {
            if (discountType == ItemDiscountType.PERCENT && value.compareTo(HUNDRED) > 0) {
                throw ApiException.badRequest("ITEM_DISCOUNT_TOO_LARGE", productName + ": a discount can't be more than 100%");
            }
            BigDecimal amount = discountType == ItemDiscountType.PERCENT
                    ? Order.money(gross.multiply(value).divide(HUNDRED, 2, RoundingMode.HALF_UP))
                    : value;
            if (amount.compareTo(gross) > 0) {
                throw ApiException.badRequest("ITEM_DISCOUNT_TOO_LARGE", productName + ": the discount is more than the product's price");
            }
            this.discountType = discountType;
            this.discountValue = value;
            this.discountAmount = amount;
        }
        this.lineTotal = gross.subtract(this.discountAmount);
        for (int i = 0; i < imageFiles.size(); i++) {
            StoredFile file = imageFiles.get(i);
            images.add(new OrderItemImage(this, file, i, imageDescriptions.get(file.getId())));
        }
    }

    /** Takes the picked variant's name as the colour and, unless it is "No size", its size. */
    void useStock(com.erezer.admin.stock.StockService.StockPick pick) {
        this.variantId = pick.variantId();
        this.stockItemId = pick.stockItemId();
        this.color = pick.variantName();
        if (pick.size() != null) {
            this.size = pick.size();
        }
    }

    public Long getVariantId() {
        return variantId;
    }

    public Long getStockItemId() {
        return stockItemId;
    }

    void attachTo(Order order, int position) {
        this.order = order;
        this.position = position;
    }

    public Long getId() {
        return id;
    }

    public int getPosition() {
        return position;
    }

    public String getProductName() {
        return productName;
    }

    public String getProductCode() {
        return productCode;
    }

    public String getDescription() {
        return description;
    }

    public String getColor() {
        return color;
    }

    public String getSize() {
        return size;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public int getQuantity() {
        return quantity;
    }

    public BigDecimal getLineTotal() {
        return lineTotal;
    }

    /** Before this line's discount: unit price × quantity. */
    public BigDecimal getGrossTotal() {
        return lineTotal.add(discountAmount);
    }

    public ItemDiscountType getDiscountType() {
        return discountType;
    }

    public BigDecimal getDiscountValue() {
        return discountValue;
    }

    public BigDecimal getDiscountAmount() {
        return discountAmount;
    }

    /** What one piece costs after this line's discount. */
    public BigDecimal getNetUnitPrice() {
        return quantity == 0 ? unitPrice : lineTotal.divide(BigDecimal.valueOf(quantity), 10, RoundingMode.HALF_UP);
    }

    public List<OrderItemImage> getImages() {
        return Collections.unmodifiableList(images);
    }
}
