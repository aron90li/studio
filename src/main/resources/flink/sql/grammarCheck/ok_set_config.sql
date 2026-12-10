-- 通过：SET 的两种写法
SET 'parallelism.default' = '1';
SET pipeline.name = 'grammar-check-set';

CREATE TABLE snk (id BIGINT) WITH ('connector' = 'print');
