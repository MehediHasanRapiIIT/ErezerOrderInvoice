-- A discount on one product line, as a percentage or a flat amount. line_total is the amount after it, so the
-- subtotal, total, due, courier collection and sales all follow. The order's own discount still applies on top.
ALTER TABLE order_items ADD COLUMN discount_type VARCHAR(10) CHECK (discount_type IN ('PERCENT', 'FLAT'));
ALTER TABLE order_items ADD COLUMN discount_value NUMERIC(12, 2) NOT NULL DEFAULT 0 CHECK (discount_value >= 0);
ALTER TABLE order_items ADD COLUMN discount_amount NUMERIC(12, 2) NOT NULL DEFAULT 0 CHECK (discount_amount >= 0);
