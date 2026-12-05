-- Staff edits of orders that came from the Erezer shop (customer, products, delivery, discount). The shop reads this
-- list (after the last id it saw) to bring its own copy up to date. Edits the shop itself made are not listed.
CREATE TABLE shop_order_edits
(
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id  BIGINT      NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    edited_by BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    edited_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_shop_order_edits_order ON shop_order_edits (order_id);
