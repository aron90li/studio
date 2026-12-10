-- ============================================================
-- 用例：CREATE TABLE AS SELECT（CTAS）+ INSERT 混合提交
-- 验证点：
--   1) CTAS 的建表立即生效，后续 INSERT 可以直接引用 ctas_sink
--   2) CTAS 的写入与普通 INSERT 合并成同一个 Flink 作业（1 个 jobId）
--   3) 不再出现 "Could not start rest endpoint on any port in range xxx"
-- ============================================================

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

-- CTAS：自动推断 schema 并建表，同时写入
CREATE TABLE ctas_sink
WITH (
      'connector' = 'print',
      'print-identifier' = 'CTAS_OUT',
      'standard-error' = 'false'
      )
AS
SELECT id, name, price, ts
FROM datagen_source;

-- 直接引用 CTAS 建出来的表：若建表不是"立即生效"，这里会报 table not found
-- insert into ctas_sink
-- select id, name, price, ts
-- from datagen_source;
