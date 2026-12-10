-- 通过：建视图（DDL，不产生作业）
CREATE TABLE src (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'datagen',
      'fields.id.kind' = 'sequence',
      'fields.id.start' = '1',
      'fields.id.end' = '100'
      );

CREATE VIEW src_view AS
SELECT id, name FROM src;

SELECT * FROM src_view;
