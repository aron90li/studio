-- 不通过：同名表重复创建
CREATE TABLE dup (id BIGINT) WITH ('connector' = 'print');
CREATE TABLE dup (id BIGINT) WITH ('connector' = 'print');
