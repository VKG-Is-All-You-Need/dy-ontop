CREATE TABLE app.suppliers (
  tenant_id varchar(128) NOT NULL,
  supplier_id bigint NOT NULL,
  name text NOT NULL,
  review_status text NOT NULL CHECK (review_status IN ('ACTIVE', 'ON_HOLD')),
  row_version bigint NOT NULL DEFAULT 0,
  review_note varchar(500),
  PRIMARY KEY (tenant_id, supplier_id)
);
CREATE TABLE app.warehouses (
  tenant_id varchar(128) NOT NULL,
  warehouse_id bigint NOT NULL,
  name text NOT NULL,
  PRIMARY KEY (tenant_id, warehouse_id)
);
CREATE TABLE app.procurement_routes (
  tenant_id varchar(128) NOT NULL,
  order_id bigint NOT NULL,
  supplier_id bigint NOT NULL,
  warehouse_id bigint NOT NULL,
  PRIMARY KEY (tenant_id, order_id),
  FOREIGN KEY (tenant_id, order_id) REFERENCES app.orders (tenant_id, order_id) ON DELETE CASCADE,
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES app.suppliers (tenant_id, supplier_id),
  FOREIGN KEY (tenant_id, warehouse_id) REFERENCES app.warehouses (tenant_id, warehouse_id)
);
INSERT INTO app.suppliers (tenant_id, supplier_id, name, review_status) VALUES
  ('north', 10, 'Northline Supply', 'ACTIVE'),
  ('north', 11, 'Clearpoint Devices', 'ACTIVE'),
  ('north', 12, 'Fieldwork Industrial', 'ON_HOLD');
INSERT INTO app.warehouses VALUES
  ('north', 20, 'Harbor Distribution Center'),
  ('north', 21, 'Riverside Receiving');
INSERT INTO app.procurement_routes VALUES
  ('north', 42, 10, 20), ('north', 43, 11, 21), ('north', 48, 12, 21), ('north', 74, 10, 20);

-- Serialize the approval check with supplier status changes on the same supplier row.
CREATE FUNCTION app.guard_procurement_approval() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE supplier_review_status text;
BEGIN
  IF NEW.status = 'APPROVED' AND OLD.status <> 'APPROVED' THEN
    SELECT s.review_status INTO supplier_review_status
      FROM app.procurement_routes r JOIN app.suppliers s USING (tenant_id, supplier_id)
      WHERE r.tenant_id = NEW.tenant_id AND r.order_id = NEW.order_id
      FOR SHARE OF s;
    IF supplier_review_status = 'ON_HOLD' THEN
      RAISE EXCEPTION 'The supplier is on hold' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER guard_procurement_approval BEFORE UPDATE ON app.orders
  FOR EACH ROW EXECUTE FUNCTION app.guard_procurement_approval();
