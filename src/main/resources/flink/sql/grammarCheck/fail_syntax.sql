-- 不通过：语法错误（缺右括号）
CREATE TABLE broken (
    id BIGINT
WITH (
      'connector' = 'print'
      );
