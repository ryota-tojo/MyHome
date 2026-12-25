ALTER TABLE shopping ADD COLUMN settled_at timestamp;

CREATE FUNCTION record_shopping_settlement_time() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.settlement = 2 THEN
        NEW.settled_at := CURRENT_TIMESTAMP;
    ELSE
        NEW.settled_at := NULL;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER shopping_settlement_time
BEFORE UPDATE OF settlement ON shopping
FOR EACH ROW
WHEN (OLD.settlement IS DISTINCT FROM NEW.settlement)
EXECUTE FUNCTION record_shopping_settlement_time();
