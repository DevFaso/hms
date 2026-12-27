-- =====================================================================
-- V790: "Online booking" on a visit type starts to count.
--
-- The setting (clinical.visit_types.patient_bookable, V121, default
-- FALSE) was saved and never read: patients were offered and could book
-- the slots of every visit type. From this release a patient is offered,
-- and may book or move a visit to, only the slots of a visit type that
-- has it on (and the slots of no visit type).
--
-- So that no slot offered until today disappears with the deploy, every
-- visit type that exists is switched on, once. A hospital then switches
-- off the types it wants kept for the desk. Visit types created after
-- this keep the column default (off): the form asks the question.
--
-- One statement on a small reference table. Runs once (Liquibase); run
-- again it changes nothing.
-- =====================================================================
UPDATE clinical.visit_types
   SET patient_bookable = TRUE
 WHERE patient_bookable = FALSE;
