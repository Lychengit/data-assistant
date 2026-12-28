-- 附件批次只在失联重试时更换；确认后继续沿用原批次。
ALTER TABLE agent_scheduled_run ADD COLUMN artifact_generation integer NOT NULL DEFAULT 0;
ALTER TABLE artifact ADD COLUMN report_generation integer;

-- 只接管旧期次当前绑定的附件，旧尝试遗留的附件仍不可见。
UPDATE artifact a SET report_generation=0
FROM agent_scheduled_run r
WHERE a.report_run_id=r.id AND a.artifact_id=r.artifact_id::text
  AND a.owner_user_id=r.owner_user_id AND a.session_id=r.session_id;
UPDATE artifact SET expires_at=clock_timestamp()
WHERE report_run_id IS NOT NULL AND report_generation IS NULL;

CREATE INDEX artifact_scheduled_generation ON artifact(report_run_id,report_generation)
    WHERE report_run_id IS NOT NULL;
ALTER TABLE agent_scheduled_run DROP COLUMN artifact_id, DROP COLUMN artifact_name;

-- 旧批次不可再交付；对象由现有附件过期巡检删除。
CREATE FUNCTION expire_superseded_scheduled_artifacts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.artifact_generation <> OLD.artifact_generation THEN
        UPDATE artifact SET expires_at=clock_timestamp()
        WHERE report_run_id=NEW.id AND report_generation=OLD.artifact_generation;
    END IF;
    IF NEW.state IS DISTINCT FROM OLD.state
       AND NEW.state IN ('failed','cancelled','timed_out','outcome_unknown','resolved') THEN
        UPDATE artifact SET expires_at=clock_timestamp()
        WHERE report_run_id=NEW.id AND report_generation=NEW.artifact_generation;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER scheduled_artifact_generation_changed
AFTER UPDATE OF artifact_generation,state ON agent_scheduled_run
FOR EACH ROW EXECUTE FUNCTION expire_superseded_scheduled_artifacts();
