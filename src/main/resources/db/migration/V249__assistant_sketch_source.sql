-- V249: «Помічник» 3 — «Скласти кошторис» from the measurements (iteration-assistant-3).
--
-- assistant_session.source — how the run began: VOICE (told or typed, 2a) or SKETCH (made by code from the object's
--   measured rooms and the master's answers — no words are kept, no model is called). The admin funnel and «Готово»
--   read it; every existing run was told.

ALTER TABLE assistant_session ADD COLUMN source varchar(10) NOT NULL DEFAULT 'VOICE';
ALTER TABLE assistant_session ADD CONSTRAINT assistant_session_source_check CHECK (source IN ('VOICE', 'SKETCH'));
