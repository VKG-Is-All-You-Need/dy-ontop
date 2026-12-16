CREATE SCHEMA app;

CREATE TABLE app.orders (
    tenant_id VARCHAR(128) NOT NULL,
    order_id BIGINT NOT NULL,
    row_version BIGINT NOT NULL CHECK (row_version >= 0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'CANCELLED')),
    decision_note VARCHAR(500),
    PRIMARY KEY (tenant_id, order_id)
);

INSERT INTO app.orders (tenant_id, order_id, row_version, status) VALUES
    ('north', 42, 7, 'PENDING'),
    ('north', 46, 1, 'CANCELLED'),
    ('south', 42, 3, 'PENDING');
