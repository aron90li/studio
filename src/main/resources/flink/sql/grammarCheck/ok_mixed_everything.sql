-- 通过：SET + DDL + CTAS + EXECUTE 块 + 普通 INSERT 混合
SET 'parallelism.default' = '1';
SET pipeline.name = 'grammar-check-mixed';

CREATE TABLE src (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'datagen',
      'rows-per-second' = '1',
      'fields.id.kind' = 'sequence',
      'fields.id.start' = '1',
      'fields.id.end' = '100'
      );

CREATE TABLE snk (id BIGINT, name STRING) WITH ('connector' = 'print');

CREATE TABLE ctas_sink
WITH ('connector' = 'print')
AS
SELECT id, name FROM src;

INSERT INTO snk
SELECT * FROM src;

EXECUTE STATEMENT SET
BEGIN
    INSERT INTO snk SELECT * FROM src /*+ OPTIONS('scan.parallelism'='1') */;
    INSERT INTO ctas_sink SELECT * FROM src;
END;

INSERT INTO ctas_sink
SELECT * FROM src;
