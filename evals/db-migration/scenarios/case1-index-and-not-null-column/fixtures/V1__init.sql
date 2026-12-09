CREATE TABLE products (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    seller_id   BIGINT       NOT NULL,
    brand_id    BIGINT       NOT NULL,
    name        VARCHAR(200) NOT NULL,
    price       INT          NOT NULL,
    created_at  DATETIME     NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_products_seller_id (seller_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
