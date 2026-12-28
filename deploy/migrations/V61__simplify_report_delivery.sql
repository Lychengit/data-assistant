-- 已有且尚未过期的分析附件沿聊天记录保留；已经过期的附件不复活。
UPDATE artifact SET expires_at=NULL
WHERE source_versions IS NOT NULL AND expires_at > clock_timestamp();

-- 失败期次保留已经登记的附件；重试换代时旧附件仍按原规则隔离。
CREATE OR REPLACE FUNCTION expire_superseded_scheduled_artifacts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.artifact_generation <> OLD.artifact_generation THEN
        UPDATE artifact SET expires_at=clock_timestamp()
        WHERE report_run_id=NEW.id AND report_generation=OLD.artifact_generation;
    END IF;
    RETURN NEW;
END;
$$;

-- 仅移除上传恢复元数据，不删除对象或附件记录。
ALTER TABLE artifact DROP COLUMN upload_batch_id;
DROP TABLE report_upload_item;
DROP TABLE report_upload_batch;

-- 仅存本期文件名和交付状态，用于聊天展示失败项；重领时清空，不包含分析数据。
ALTER TABLE agent_scheduled_run ADD COLUMN analysis_delivery jsonb NOT NULL DEFAULT '{}'::jsonb;
