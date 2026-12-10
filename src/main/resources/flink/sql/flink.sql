-- datagen 源表
CREATE TABLE datagen_source
(
    id    BIGINT,
    name  STRING,
    price DECIMAL(10, 2),
    ts    TIMESTAMP(3)
) WITH (
      'connector' = 'datagen',
      'rows-per-second' = '2', -- 每秒 2 条
      'fields.id.kind' = 'sequence',
      'fields.id.start' = '1',
      'fields.id.end' = '1000000',
      'fields.name.length' = '8',
      'fields.price.min' = '10.00',
      'fields.price.max' = '1000.00'
      );

-- print 控制台 sink
CREATE TABLE print_sink
(
    id    BIGINT,
    name  STRING,
    price DECIMAL(10, 2),
    ts    TIMESTAMP(3)
) WITH (
      'connector' = 'print',
      'print-identifier' = 'DEBUG_OUT', -- 输出前缀，方便检索
      'standard-error' = 'false' -- false → stdout；true → stderr
      );

CREATE TABLE print_sink2
(
    id    BIGINT,
    name  STRING,
    price DECIMAL(10, 2),
    ts    TIMESTAMP(3)
) WITH (
      'connector' = 'print',
      'print-identifier' = 'DEBUG_OUT2', -- 输出前缀，方便检索
      'standard-error' = 'false' -- false → stdout；true → stderr
      );

-- 写入
INSERT INTO print_sink
SELECT *
FROM datagen_source;

insert into print_sink2
select *
from datagen_source;
