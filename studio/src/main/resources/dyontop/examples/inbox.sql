INSERT INTO app.orders (tenant_id, order_id, row_version, status) VALUES
  ('north', 43, 3, 'PENDING'),
  ('north', 48, 2, 'PENDING')
ON CONFLICT (tenant_id, order_id) DO NOTHING;

CREATE TABLE IF NOT EXISTS app.order_details (
  tenant_id varchar(128) NOT NULL,
  order_id bigint NOT NULL,
  subject text NOT NULL,
  supplier text NOT NULL,
  amount numeric(12, 2) NOT NULL,
  requester text NOT NULL,
  purpose text NOT NULL,
  PRIMARY KEY (tenant_id, order_id),
  FOREIGN KEY (tenant_id, order_id) REFERENCES app.orders (tenant_id, order_id) ON DELETE CASCADE
);

INSERT INTO app.order_details (tenant_id, order_id, subject, supplier, amount, requester, purpose) VALUES
  ('north', 42, 'Warehouse safety equipment', 'Northline Supply', 12800.00, 'Mei Chen',
   'Replace expired safety equipment ahead of the warehouse inspection.'),
  ('north', 43, 'Barcode scanner replacement', 'Clearpoint Devices', 4860.00, 'Rui Lin',
   'Replace two scanners on the inbound receiving line.'),
  ('north', 48, 'Forklift servicing', 'Fieldwork Industrial', 7350.00, 'An Xu',
   'Schedule annual servicing for the equipment on the second shift.'),
  ('north', 74, 'Packing supplies', 'Northline Supply', 2140.00, 'Mei Chen',
   'Replenish cartons and labels for the next outbound shipment.')
ON CONFLICT (tenant_id, order_id) DO NOTHING;
