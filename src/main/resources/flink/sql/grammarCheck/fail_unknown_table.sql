-- 不通过：源表不存在
CREATE TABLE snk (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'print'
      );

INSERT INTO snk
SELECT id, name
FROM table_not_exist;
