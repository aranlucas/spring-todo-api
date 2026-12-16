ALTER TABLE todos ALTER COLUMN email DROP NOT NULL;
ALTER TABLE todos ADD COLUMN owner_sub VARCHAR(255);
ALTER TABLE todos ADD CONSTRAINT todos_have_owner CHECK (owner_sub IS NOT NULL OR email IS NOT NULL);
CREATE INDEX idx_todos_owner_sub_id ON todos (owner_sub, id);
