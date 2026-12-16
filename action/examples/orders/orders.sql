CREATE SCHEMA app;

CREATE TABLE app.order_identities (
    tenant_id VARCHAR(128) NOT NULL,
    order_id BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, order_id)
);

CREATE TABLE app.orders (
    tenant_id VARCHAR(128) NOT NULL,
    order_id BIGINT NOT NULL,
    row_version BIGINT NOT NULL CHECK (row_version >= 0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'CANCELLED')),
    decision_note VARCHAR(500),
    PRIMARY KEY (tenant_id, order_id)
);

CREATE FUNCTION app.preserve_order_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        INSERT INTO app.order_identities (tenant_id, order_id) VALUES (NEW.tenant_id, NEW.order_id);
    ELSIF (NEW.tenant_id, NEW.order_id) IS DISTINCT FROM (OLD.tenant_id, OLD.order_id)
          OR NEW.row_version <> OLD.row_version + 1 THEN
        RAISE EXCEPTION 'Order identity is immutable and updates must advance the version' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER preserve_order_identity
    BEFORE INSERT OR UPDATE ON app.orders
    FOR EACH ROW EXECUTE FUNCTION app.preserve_order_identity();

CREATE TABLE app.order_notes (
    tenant_id VARCHAR(128) NOT NULL,
    order_id BIGINT NOT NULL,
    label TEXT NOT NULL,
    PRIMARY KEY (tenant_id, order_id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES app.orders (tenant_id, order_id) ON DELETE CASCADE
);

INSERT INTO app.orders (tenant_id, order_id, row_version, status) VALUES ('north', 42, 7, 'PENDING');
