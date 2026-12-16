UPDATE app.orders
   SET status = 'APPROVED',
       decision_note = ?,
       row_version = row_version + 1
 WHERE tenant_id = ?
   AND order_id = ?
   AND row_version = ?
   AND status = 'PENDING'
