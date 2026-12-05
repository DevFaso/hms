ALTER TABLE security.user_role_hospital_assignment
    ADD COLUMN activation_sms_accepted_at timestamp;

UPDATE security.user_role_hospital_assignment a
SET activation_sms_accepted_at = r.accepted_at
FROM (SELECT assignment_id, MAX(accepted_at) AS accepted_at
      FROM platform.sms_delivery_receipts
      WHERE purpose = 'ACTIVATION'
      GROUP BY assignment_id) r
WHERE a.id = r.assignment_id;
