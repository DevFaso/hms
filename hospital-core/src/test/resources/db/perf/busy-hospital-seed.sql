-- One busy, made-up hospital: a year of activity on a register of :patients patients.
-- Read by BusyHospitalLoad (test code only). Every name, number and identifier is fictional.
-- Written set-wise (generate_series) so 50 000 patients seed in well under a minute; the
-- foreign-key triggers are off for the session (session_replication_role = replica), so every
-- id below is derived from its row number (md5(...)::uuid) and points at a row this script writes.
--
-- :patients is replaced by the caller before the script runs; everything else scales from it.

SET session_replication_role = replica;

-- ── the organisation, the busy hospital (H) and another hospital (O) ──────────────────────
INSERT INTO hospital.organizations (id, code, name, type, active, created_at, updated_at)
VALUES (md5('busy-org')::uuid, 'BUSY-ORG', 'Organisation fictive', 'HOSPITAL_CHAIN', true, now(), now());

INSERT INTO hospital.hospitals (id, code, name, organization_id, active, city, country, created_at, updated_at)
VALUES (md5('busy-h')::uuid, 'BUSY0', 'Centre hospitalier fictif', md5('busy-org')::uuid, true, 'Ville fictive', 'Burkina Faso', now(), now()),
       (md5('busy-o')::uuid, 'BUSY1', 'Clinique voisine fictive', md5('busy-org')::uuid, true, 'Ville fictive', 'Burkina Faso', now(), now());

-- ── staff: one account per desk role, and the clinical teams ─────────────────────────────
-- (key, role code, job title): r = reception, a = hospital admin, b = billing, l = lab,
-- p = pharmacist, d1..d40 doctors, n1..n40 nurses.
CREATE TEMP TABLE busy_staff AS
SELECT key, role_code, job_title, md5('su' || key)::uuid AS user_id, md5('sa' || key)::uuid AS assignment_id,
       md5('st' || key)::uuid AS staff_id, ordinal
FROM (
    VALUES ('r', 'ROLE_RECEPTIONIST', 'RECEPTIONIST', 0), ('a', 'ROLE_HOSPITAL_ADMIN', 'HOSPITAL_ADMIN', 0),
           ('b', 'ROLE_BILLING_SPECIALIST', 'BILLING_SPECIALIST', 0), ('l', 'ROLE_LAB_SCIENTIST', 'LAB_SCIENTIST', 0),
           ('p', 'ROLE_PHARMACIST', 'PHARMACIST', 0)
    UNION ALL SELECT 'd' || g, 'ROLE_DOCTOR', 'DOCTOR', g FROM generate_series(1, 40) g
    UNION ALL SELECT 'n' || g, 'ROLE_NURSE', 'NURSE', g FROM generate_series(1, 40) g
) s(key, role_code, job_title, ordinal);

INSERT INTO security.users (id, username, password_hash, email, first_name, last_name, phone_number, is_active,
                            is_deleted, created_at, updated_at)
SELECT user_id, 'busy.' || key, 'hashed-password', 'busy.' || key || '@staff.test', 'Agent', 'Fictif ' || key,
       '+2265' || lpad((9000000 + row_number() OVER (ORDER BY key))::text, 7, '0'), true, false, now(), now()
FROM busy_staff;

INSERT INTO security.user_roles (user_id, role_id)
SELECT s.user_id, r.id FROM busy_staff s JOIN security.roles r ON r.code = s.role_code;

INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, is_active, assigned_at,
                                                    start_date, assignment_code, description, created_at, updated_at)
SELECT s.assignment_id, s.user_id, r.id, md5('busy-h')::uuid, true, now() - interval '400 days',
       current_date - 400, 'BUSY-' || s.key, s.role_code, now(), now()
FROM busy_staff s JOIN security.roles r ON r.code = s.role_code;

INSERT INTO hospital.departments (id, hospital_id, code, name, is_active, assignment_id, created_at, updated_at)
SELECT md5('dep' || g)::uuid, md5('busy-h')::uuid, 'DEP' || g,
       (ARRAY['Médecine générale', 'Pédiatrie', 'Maternité', 'Urgences', 'Chirurgie', 'Cardiologie',
              'Ophtalmologie', 'Dermatologie'])[g], true, md5('saa')::uuid, now(), now()
FROM generate_series(1, 8) g;

INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, department_id, active, employment_type,
                            job_title, name, start_date, created_at, updated_at)
SELECT staff_id, user_id, md5('busy-h')::uuid, assignment_id,
       CASE WHEN ordinal > 0 THEN md5('dep' || (1 + ordinal % 8))::uuid END, true, 'FULL_TIME', job_title,
       'Agent Fictif ' || key, current_date - 400, now(), now()
FROM busy_staff;

-- ── the register: :patients patients at H, 500 more at O only ────────────────────────────
CREATE TEMP TABLE busy_n AS SELECT g FROM generate_series(1, :patients) g;

INSERT INTO security.users (id, username, password_hash, email, first_name, last_name, phone_number, is_active,
                            is_deleted, created_at, updated_at)
SELECT md5('pu' || g)::uuid, 'busy.patient' || g, 'hashed-password', 'busy.patient' || g || '@patient.test',
       'Patient', 'Fictif', '+2267' || lpad(g::text, 7, '0'), true, false, now(), now()
FROM generate_series(1, :patients + 500) g;

INSERT INTO clinical.patients (id, user_id, first_name, last_name, date_of_birth, gender, phone_number_primary,
                               email, country, hospital_id, organization_id, is_active, created_at, updated_at)
SELECT md5('p' || g)::uuid, md5('pu' || g)::uuid,
       (ARRAY['Aminata', 'Fatimata', 'Abdoul', 'Awa', 'Mariam', 'Salif', 'Issa', 'Rasmané', 'Boukaré', 'Djénéba',
              'Adama', 'Ousmane', 'Safiatou', 'Moussa', 'Bintou', 'Ibrahim'])[1 + g % 16],
       (ARRAY['Ouédraogo', 'Sawadogo', 'Kaboré', 'Traoré', 'Zongo', 'Compaoré', 'Ilboudo', 'Nikiéma', 'Sanou',
              'Kafando'])[1 + (g / 16) % 10] || CASE WHEN g % 3 = 0 THEN '' ELSE ' ' || (g % 997) END,
       date '1950-01-01' + (g * 37) % 25000, CASE WHEN g % 2 = 0 THEN 'F' ELSE 'M' END,
       '+2267' || lpad(g::text, 7, '0'), CASE WHEN g % 3 = 0 THEN 'busy.patient' || g || '@patient.test' END,
       'Burkina Faso', CASE WHEN g <= :patients THEN md5('busy-h')::uuid ELSE md5('busy-o')::uuid END,
       md5('busy-org')::uuid, true, now() - ((g % 700) || ' days')::interval, now()
FROM generate_series(1, :patients + 500) g;

INSERT INTO clinical.patient_hospital_registrations (id, patient_id, hospital_id, mrn, is_active, stay_status,
                                                     registration_date, created_at, updated_at)
SELECT md5('pr' || g)::uuid, md5('p' || g)::uuid,
       CASE WHEN g <= :patients THEN md5('busy-h')::uuid ELSE md5('busy-o')::uuid END,
       CASE WHEN g <= :patients THEN 'BUSY0-' ELSE 'BUSY1-' END || lpad(g::text, 7, '0'), true, 'REGISTERED',
       current_date - g % 700, now() - ((g % 700) || ' days')::interval, now()
FROM generate_series(1, :patients + 500) g;

-- One patient in five has an insurance card on file.
INSERT INTO clinical.patient_insurances (id, patient_id, provider_name, policy_number, is_primary, effective_date,
                                         expiration_date, created_at, updated_at)
SELECT md5('ins' || g)::uuid, md5('p' || g)::uuid, 'Mutuelle fictive ' || (g % 4), 'POL-' || g, true,
       current_date - 300, current_date + (CASE WHEN g % 25 = 0 THEN -10 ELSE 200 END), now(), now()
FROM busy_n WHERE g % 5 = 0;

-- ── appointments: about 1.2 per patient over the year and the next fortnight, 400 today ─────
INSERT INTO clinical.appointments (id, patient_id, hospital_id, staff_id, assignment_id, department_id,
                                   appointment_date, start_time, end_time, status, reason, created_at, updated_at)
SELECT md5('ap' || g)::uuid, md5('p' || (1 + (g * 7919) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('dep' || (1 + (1 + g % 40) % 8))::uuid,
       current_date - (g * 13) % 380 + 15, time '08:00' + ((g % 36) * interval '15 minutes'),
       time '08:15' + ((g % 36) * interval '15 minutes'),
       CASE WHEN current_date - (g * 13) % 380 + 15 > current_date THEN 'SCHEDULED'
            ELSE (ARRAY['COMPLETED', 'COMPLETED', 'COMPLETED', 'COMPLETED', 'NO_SHOW', 'CANCELLED'])[1 + g % 6] END,
       'Consultation', now() - interval '30 days', now()
FROM generate_series(1, (:patients * 6) / 5) g
WHERE current_date - (g * 13) % 380 + 15 <> current_date;

INSERT INTO clinical.appointments (id, patient_id, hospital_id, staff_id, assignment_id, department_id,
                                   appointment_date, start_time, end_time, status, reason, checked_in_at, created_at,
                                   updated_at)
SELECT md5('apt' || g)::uuid, md5('p' || (1 + (g * 104729) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('dep' || (1 + (1 + g % 40) % 8))::uuid,
       current_date, time '08:00' + ((g / 40) * interval '20 minutes'), time '08:20' + ((g / 40) * interval '20 minutes'),
       (ARRAY['SCHEDULED', 'CONFIRMED', 'CHECKED_IN', 'IN_PROGRESS', 'COMPLETED', 'NO_SHOW', 'CHECKED_IN',
              'SCHEDULED'])[1 + g % 8],
       'Consultation du jour', CASE WHEN g % 8 IN (2, 3, 4, 6) THEN now() - interval '1 hour' END,
       now() - interval '7 days', now()
FROM generate_series(1, 400) g;

-- ── visits: about 2.4 per patient over the year; today's 300, from today's appointments ──────
INSERT INTO clinical.encounters (id, patient_id, hospital_id, staff_id, assignment_id, department_id, code,
                                 encounter_type, status, encounter_date, created_at, updated_at)
SELECT md5('en' || g)::uuid, md5('p' || (1 + (g * 7919) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('dep' || (1 + (1 + g % 40) % 8))::uuid,
       'ENC-BUSY-' || g, (ARRAY['OUTPATIENT', 'CONSULTATION', 'FOLLOW_UP', 'EMERGENCY'])[1 + g % 4],
       CASE WHEN g % 50 = 0 THEN 'CANCELLED' ELSE 'COMPLETED' END,
       now() - ((1 + (g * 13) % 365) || ' days')::interval, now() - ((1 + (g * 13) % 365) || ' days')::interval, now()
FROM generate_series(1, (:patients * 12) / 5) g;

INSERT INTO clinical.encounters (id, patient_id, hospital_id, staff_id, assignment_id, department_id, code,
                                 encounter_type, status, encounter_date, appointment_id, arrival_timestamp,
                                 chief_complaint, created_at, updated_at)
SELECT md5('ent' || g)::uuid, md5('p' || (1 + (g * 104729) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('dep' || (1 + (1 + g % 40) % 8))::uuid,
       'ENC-BUSY-T' || g, CASE WHEN g % 10 = 0 THEN 'EMERGENCY' ELSE 'OUTPATIENT' END,
       (ARRAY['ARRIVED', 'TRIAGE', 'WAITING_FOR_PHYSICIAN', 'IN_PROGRESS', 'AWAITING_RESULTS', 'COMPLETED',
              'COMPLETED', 'IN_PROGRESS'])[1 + g % 8],
       now() - ((g % 9) || ' hours')::interval, md5('apt' || g)::uuid, now() - ((g % 9) || ' hours')::interval,
       'Motif fictif', now() - ((g % 9) || ' hours')::interval, now()
FROM generate_series(1, 300) g;

-- ── stays: 200 patients in a bed, 3 000 discharged over the year ─────────────────────────
INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_date_time, status,
                               chief_complaint, acuity_level, admission_type, actual_discharge_date_time,
                               created_at, updated_at)
SELECT md5('ad' || g)::uuid, md5('p' || (1 + (g * 7393 + 11) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid,
       CASE WHEN g <= 200 THEN now() - ((1 + g % 6) || ' days')::interval
            ELSE now() - ((10 + g % 350) || ' days')::interval END,
       CASE WHEN g <= 200 THEN 'ACTIVE' ELSE 'DISCHARGED' END, 'Motif fictif', 'LEVEL_3_MAJOR', 'EMERGENCY',
       CASE WHEN g > 200 THEN now() - ((5 + g % 350) || ' days')::interval END, now(), now()
FROM generate_series(1, 3200) g;

INSERT INTO clinical.encounters (id, patient_id, hospital_id, staff_id, assignment_id, department_id, code,
                                 encounter_type, status, encounter_date, admission_id, created_at, updated_at)
SELECT md5('eni' || g)::uuid, md5('p' || (1 + (g * 7393 + 11) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('dep1')::uuid, 'ENC-BUSY-I' || g,
       'INPATIENT', 'IN_PROGRESS', now() - ((1 + g % 6) || ' days')::interval, md5('ad' || g)::uuid, now(), now()
FROM generate_series(1, 200) g;

-- Vital signs: the ward's rounds and the visits' triage.
INSERT INTO clinical.patient_vital_signs (id, patient_id, hospital_id, recorded_at, heart_rate_bpm, spo2_percent,
                                          temperature_celsius, clinically_significant, created_at, updated_at)
SELECT md5('vs' || g)::uuid, md5('p' || (1 + (g * 7919) % :patients))::uuid, md5('busy-h')::uuid,
       now() - ((g % 8760) || ' hours')::interval, 60 + g % 50, 92 + g % 8, 36.5 + (g % 20) / 10.0, false, now(), now()
FROM generate_series(1, :patients) g;

-- ── billing: about 2 invoices a patient, three lines each, and their payments ──────────────
INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, encounter_id, invoice_number, invoice_date,
                                      due_date, total_amount, amount_paid, status, created_at, updated_at)
SELECT md5('inv' || g)::uuid, md5('p' || (1 + (g * 7919) % :patients))::uuid, md5('busy-h')::uuid,
       md5('en' || g)::uuid, 'INV-BUSY-' || lpad(g::text, 7, '0'),
       current_date - (1 + (g * 13) % 365), current_date - (1 + (g * 13) % 365) + 30,
       6000 + (g % 90) * 600,
       CASE (g % 20) WHEN 0 THEN 0 WHEN 1 THEN 0 WHEN 2 THEN 0 WHEN 3 THEN 3000 WHEN 4 THEN 3000
                     WHEN 5 THEN 0 WHEN 6 THEN 0 ELSE 6000 + (g % 90) * 600 END,
       CASE (g % 20) WHEN 0 THEN 'SENT' WHEN 1 THEN 'SENT' WHEN 2 THEN 'SENT' WHEN 3 THEN 'PARTIALLY_PAID'
                     WHEN 4 THEN 'PARTIALLY_PAID' WHEN 5 THEN 'DRAFT' WHEN 6 THEN 'CANCELLED' ELSE 'PAID' END,
       now() - ((1 + (g * 13) % 365) || ' days')::interval, now()
FROM generate_series(1, (:patients * 2)) g;

INSERT INTO billing.invoice_items (id, billing_invoice_id, assignment_id, item_description, item_category, quantity,
                                   unit_price, total_price, created_at, updated_at)
SELECT md5('ii' || g || '-' || k)::uuid, md5('inv' || g)::uuid, md5('sab')::uuid,
       (ARRAY['Consultation', 'Analyse', 'Médicament'])[k], (ARRAY['CONSULTATION', 'LAB', 'MEDICATION'])[k], 1,
       2000 + (g % 90) * 200, 2000 + (g % 90) * 200, now(), now()
FROM generate_series(1, (:patients * 2)) g, generate_series(1, 3) k;

INSERT INTO billing.payment_transactions (id, invoice_id, amount, payment_date, payment_method, status)
SELECT md5('pay' || g)::uuid, md5('inv' || g)::uuid,
       CASE WHEN g % 20 IN (3, 4) THEN 3000 ELSE 6000 + (g % 90) * 600 END, current_date - (1 + (g * 13) % 365),
       'CASH', 'CONFIRMED'
FROM generate_series(1, (:patients * 2)) g WHERE g % 20 NOT IN (0, 1, 2, 5, 6);

-- ── laboratory: 60 tests, 1.6 orders a patient over the year, 400 open from the last two days ──
INSERT INTO lab.lab_test_definitions (id, hospital_id, test_code, name, is_active, approval_status, category,
                                      sample_type, unit, turnaround_time_minutes, created_at, updated_at)
SELECT md5('ltd' || g)::uuid, md5('busy-h')::uuid, 'BUSY-T' || g, 'Analyse fictive ' || g, true, 'ACTIVE',
       'CHEMISTRY', 'BLOOD', 'mmol/L', 60, now(), now()
FROM generate_series(1, 60) g;

INSERT INTO lab.lab_orders (id, patient_id, hospital_id, ordering_staff_id, assignment_id, encounter_id,
                            lab_test_definition_id, order_datetime, status, priority, clinical_indication,
                            order_channel, documentation_shared_with_lab, standing_order, order_number, created_at,
                            updated_at)
SELECT md5('lo' || g)::uuid, md5('p' || (1 + (g * 7919) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('en' || g)::uuid,
       md5('ltd' || (1 + g % 60))::uuid, now() - ((1 + (g * 13) % 365) || ' days')::interval,
       CASE WHEN g % 40 = 0 THEN 'CANCELLED' ELSE 'COMPLETED' END, 'ROUTINE', 'Bilan fictif', 'ELECTRONIC', false,
       false, 'LO-BUSY-' || g, now() - ((1 + (g * 13) % 365) || ' days')::interval, now()
FROM generate_series(1, (:patients * 8) / 5) g;

INSERT INTO lab.lab_orders (id, patient_id, hospital_id, ordering_staff_id, assignment_id, encounter_id,
                            lab_test_definition_id, order_datetime, status, priority, clinical_indication,
                            order_channel, documentation_shared_with_lab, standing_order, order_number, created_at,
                            updated_at)
SELECT md5('lot' || g)::uuid, md5('p' || (1 + (g * 104729) % :patients))::uuid, md5('busy-h')::uuid,
       md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid, md5('ent' || (1 + g % 300))::uuid,
       md5('ltd' || (1 + g % 60))::uuid, now() - ((g % 48) || ' hours')::interval,
       (ARRAY['ORDERED', 'PENDING', 'COLLECTED', 'RECEIVED', 'IN_PROGRESS', 'RESULTED'])[1 + g % 6],
       CASE WHEN g % 10 = 0 THEN 'STAT' ELSE 'ROUTINE' END, 'Bilan fictif', 'ELECTRONIC', false, false,
       'LO-BUSY-T' || g, now() - ((g % 48) || ' hours')::interval, now()
FROM generate_series(1, 400) g;

INSERT INTO lab.lab_results (id, lab_order_id, assignment_id, actor_type, result_value, result_unit, result_date,
                             acknowledged, released, created_at, updated_at)
SELECT md5('lr' || g)::uuid, md5('lo' || g)::uuid, md5('sal')::uuid, 'USER', (3 + g % 7)::text, 'mmol/L',
       now() - ((1 + (g * 13) % 365) || ' days')::interval, true, true, now(), now()
FROM generate_series(1, (:patients * 8) / 5) g WHERE g % 40 <> 0;

INSERT INTO lab.lab_results (id, lab_order_id, assignment_id, actor_type, result_value, result_unit, result_date,
                             acknowledged, released, created_at, updated_at)
SELECT md5('lrt' || g)::uuid, md5('lot' || g)::uuid, md5('sal')::uuid, 'USER', (3 + g % 7)::text, 'mmol/L',
       now() - ((g % 48) || ' hours')::interval, false, true, now(), now()
FROM generate_series(1, 400) g WHERE g % 6 = 5;

-- ── pharmacy: a catalogue of 800 lines, its stock, 2 prescriptions a patient, 1 500 to fill ──
INSERT INTO clinical.pharmacies (id, hospital_id, name, active)
VALUES (md5('busy-ph')::uuid, md5('busy-h')::uuid, 'Pharmacie fictive', true);

INSERT INTO clinical.medication_catalog_items (id, hospital_id, code, name_fr, generic_name, form, strength, unit,
                                               active, controlled)
SELECT md5('mc' || g)::uuid, md5('busy-h')::uuid, 'BUSY-M' || g, 'Médicament fictif ' || g,
       'Molécule fictive ' || g, 'TABLET', '500', 'mg', true, g % 50 = 0
FROM generate_series(1, 800) g;

INSERT INTO clinical.inventory_items (id, pharmacy_id, medication_catalog_id, quantity_on_hand, reorder_threshold,
                                      reorder_quantity, unit, unit_price, active)
SELECT md5('it' || g)::uuid, md5('busy-ph')::uuid, md5('mc' || g)::uuid,
       CASE WHEN g % 12 = 0 THEN 5 ELSE 300 + g % 500 END, 50, 200, 'TABLET', 100 + g % 400, true
FROM generate_series(1, 800) g;

INSERT INTO clinical.stock_lots (id, inventory_item_id, lot_number, expiry_date, initial_quantity,
                                 remaining_quantity, received_date)
SELECT md5('sl' || g || '-' || k)::uuid, md5('it' || g)::uuid, 'LOT-' || g || '-' || k,
       current_date + 30 * k + g % 300, 500, CASE WHEN g % 12 = 0 THEN 2 ELSE 100 + g % 160 END,
       current_date - 100 + k
FROM generate_series(1, 800) g, generate_series(1, 3) k;

INSERT INTO clinical.prescriptions (id, patient_id, hospital_id, encounter_id, staff_id, assignment_id,
                                    medication_name, medication_display_name, medication_catalog_item_id, dosage,
                                    route, frequency, duration, quantity, status, signed_at, allergies_reviewed,
                                    contraindications_reviewed, controlled_substance, inpatient_order,
                                    interactions_reviewed, requires_cosign, created_at, updated_at)
SELECT md5('rx' || g)::uuid, md5('p' || (1 + (g * 7919) % :patients))::uuid, md5('busy-h')::uuid,
       md5('en' || g)::uuid, md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid,
       'Médicament fictif ' || (1 + g % 800), 'Médicament fictif ' || (1 + g % 800), md5('mc' || (1 + g % 800))::uuid,
       '500 mg', 'ORAL', 'q8h', '5 jours', 15,
       (ARRAY['DISPENSED', 'DISPENSED', 'DISPENSED', 'DISPENSED', 'DISPENSED', 'DISPENSED', 'CANCELLED',
              'DISCONTINUED', 'DISPENSED', 'DISPENSED'])[1 + g % 10],
       now() - ((1 + (g * 13) % 365) || ' days')::interval, true, true, false, false, true, false,
       now() - ((1 + (g * 13) % 365) || ' days')::interval, now()
FROM generate_series(1, (:patients * 2)) g;

INSERT INTO clinical.prescriptions (id, patient_id, hospital_id, encounter_id, staff_id, assignment_id,
                                    medication_name, medication_display_name, medication_catalog_item_id, dosage,
                                    route, frequency, duration, quantity, status, signed_at, allergies_reviewed,
                                    contraindications_reviewed, controlled_substance, inpatient_order,
                                    interactions_reviewed, requires_cosign, created_at, updated_at)
SELECT md5('rxt' || g)::uuid, md5('p' || (1 + (g * 104729) % :patients))::uuid, md5('busy-h')::uuid,
       md5('ent' || (1 + g % 300))::uuid, md5('std' || (1 + g % 40))::uuid, md5('sad' || (1 + g % 40))::uuid,
       'Médicament fictif ' || (1 + g % 800), 'Médicament fictif ' || (1 + g % 800), md5('mc' || (1 + g % 800))::uuid,
       '500 mg', 'ORAL', 'q8h', '5 jours', 15, CASE WHEN g % 3 = 0 THEN 'TRANSMITTED' ELSE 'SIGNED' END,
       now() - ((g % 72) || ' hours')::interval, true, true, false, false, true, false,
       now() - ((g % 72) || ' hours')::interval, now()
FROM generate_series(1, 1500) g;

SET session_replication_role = origin;
