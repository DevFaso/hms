-- Configured choices are reviewed with each test definition; existing definitions remain unchanged.
ALTER TABLE lab.lab_test_definitions ADD COLUMN IF NOT EXISTS qualitative_choices VARCHAR(2048);
