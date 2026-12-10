-- 通过：SET + EXECUTE STATEMENT SET + optimizer hint
SET 'pipeline.name' = 'grammar-check-execute';
SET parallelism.default = 1;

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

CREATE TABLE snk1 (id BIGINT, name STRING) WITH ('connector' = 'print');
CREATE TABLE snk2 (id BIGINT, name STRING) WITH ('connector' = 'print');

EXECUTE STATEMENT SET
BEGIN
    INSERT INTO snk1 SELECT * FROM src /*+ OPTIONS('scan.parallelism'='1') */;
    INSERT INTO snk2 SELECT * FROM src;
END;
