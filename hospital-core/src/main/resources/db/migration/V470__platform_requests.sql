-- V470: the requests a hospital administrator sends to the platform (QA D4704, r82).
--
-- A request was filed only as in-basket items to the platform administrators, so its sender could
-- never see it again. Each request is now kept here as well: the hospital it comes from, who sent
-- it, the subject and the message (both encrypted at rest by the application, hence TEXT). Its
-- status is not stored: it is read from the platform administrators' in-basket items for the
-- request (reference type PLATFORM_REQUEST, reference id = this id).
--
-- Additive and idempotent. Requests sent before this migration are not recovered (they exist only
-- as in-basket items). No automated rollback (forward-only).

CREATE TABLE IF NOT EXISTS platform.platform_requests (
    id                 uuid         PRIMARY KEY,
    hospital_id        uuid         NOT NULL,
    requester_user_id  uuid         NOT NULL,
    requester_name     varchar(255),
    subject            text         NOT NULL,
    message            text         NOT NULL,
    created_at         timestamp    NOT NULL,
    updated_at         timestamp    NOT NULL,
    CONSTRAINT fk_platform_request_hospital FOREIGN KEY (hospital_id) REFERENCES hospital.hospitals (id),
    CONSTRAINT fk_platform_request_requester FOREIGN KEY (requester_user_id) REFERENCES security.users (id)
);

CREATE INDEX IF NOT EXISTS idx_platform_request_hospital_created
    ON platform.platform_requests (hospital_id, created_at);
