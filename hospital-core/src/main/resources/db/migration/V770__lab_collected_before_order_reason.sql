-- V770 (owner decision, lab): a sample collected before its order was entered is accepted with a short reason,
-- instead of being refused. The reason is kept beside the collection time, on the specimen and on the culture
-- report, as the rejection reason (V239) and the correction reason of the same tables are. Additive, nullable:
-- no existing row carries one. No automated rollback: forward-only.
ALTER TABLE lab.lab_specimens
    ADD COLUMN IF NOT EXISTS collected_before_order_reason VARCHAR(500);

ALTER TABLE lab.micro_culture_results
    ADD COLUMN IF NOT EXISTS collected_before_order_reason VARCHAR(500);
