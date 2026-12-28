-- A legacy cancellation has no reliable event time. Keep it unknown.
ALTER TABLE lab.lab_orders ADD COLUMN cancelled_at timestamp without time zone;
