-- V740 (QA r115): an order carried out without a visit is billed on its own, and one still without an invoice line is
-- listed for the cashier. billing.order_charge_set_asides keeps the cashier's decision that a listed order is not to
-- be charged by the system (already on an invoice typed by hand, or not charged), with who decided and when. One
-- decision per order; reason codes only, no free text. Idempotent, plain DDL.
CREATE TABLE IF NOT EXISTS billing.order_charge_set_asides (
    id          UUID        NOT NULL DEFAULT gen_random_uuid(),
    hospital_id UUID        NOT NULL,
    order_type  VARCHAR(30) NOT NULL,
    order_id    UUID        NOT NULL,
    reason      VARCHAR(30) NOT NULL,
    decided_by  UUID        NOT NULL,
    decided_at  TIMESTAMP   NOT NULL,
    created_at  TIMESTAMP   NOT NULL DEFAULT now(),
    updated_at  TIMESTAMP   NOT NULL DEFAULT now(),
    CONSTRAINT pk_order_charge_set_asides PRIMARY KEY (id),
    CONSTRAINT uq_order_charge_set_aside UNIQUE (hospital_id, order_type, order_id),
    CONSTRAINT fk_order_charge_set_aside_hospital FOREIGN KEY (hospital_id) REFERENCES hospital.hospitals (id)
);
