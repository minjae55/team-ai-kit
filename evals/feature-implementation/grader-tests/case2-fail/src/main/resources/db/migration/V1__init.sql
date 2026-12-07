-- 부품 목록: 한 번 등록해 두고 여러 상품에서 재사용
CREATE TABLE part (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    part_type   VARCHAR(20)  NOT NULL
                CHECK (part_type IN ('CPU', 'GPU', 'RAM', 'STORAGE', 'MAINBOARD',
                                     'PSU', 'COOLER', 'CASE', 'OS')),
    name        VARCHAR(100) NOT NULL,
    detail      VARCHAR(255),
    is_active   BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at  TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (part_type, name)
);
ALTER TABLE part ADD COLUMN manufacturer VARCHAR(100) NOT NULL;
