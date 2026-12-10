-- 不通过：connector 不存在（建表是懒加载，必须真用它才会实例化 connector）
CREATE TABLE broken (
    id BIGINT
) WITH (
      'connector' = 'no_such_connector'
      );

INSERT INTO broken
SELECT 1;
