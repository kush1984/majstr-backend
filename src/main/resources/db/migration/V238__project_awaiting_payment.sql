-- «Очікує оплату» (iteration-final-act, owner 2026-12-09): a master closed the work with a FINAL act, the
-- object went to «Завершено», and nobody saw that the client still owed money — «треба всі закриті обʼєкти
-- перебирати і дивитись, в яких ще є залишки». A completion with money still owed now parks the object in
-- AWAITING_PAYMENT; the payment that clears the debt completes it (ProjectService.settleIfPaid).

ALTER TABLE projects DROP CONSTRAINT projects_status_check;
ALTER TABLE projects ADD CONSTRAINT projects_status_check
    CHECK (status IN ('DRAFT', 'ESTIMATING', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED', 'AWAITING_PAYMENT'));

DO $$
DECLARE
    n integer;
BEGIN
    SELECT COUNT(*) INTO n FROM projects WHERE status = 'AWAITING_PAYMENT';
    IF n > 0 THEN
        RAISE EXCEPTION 'V238: % object(s) came out awaiting payment', n;
    END IF;
END $$;
