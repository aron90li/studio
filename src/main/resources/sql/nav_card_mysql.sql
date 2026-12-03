-- ==============================================
-- 导航卡片表，登录后的导航页使用
-- 数据按用户隔离，用户只能看到/操作自己的卡片，删除为物理删除
-- 图标和背景存标识，前端按标识渲染预设的 emoji 和渐变背景
-- ==============================================
CREATE TABLE if not exists nav_card
(
    id           BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '自增主键,技术主键,不参与业务',
    card_id      BIGINT UNIQUE  NOT NULL COMMENT '业务id,java使用Long,前端使用String',
    user_id      BIGINT         NOT NULL COMMENT '所属用户id,数据按用户隔离',
    card_name    VARCHAR(64)    NOT NULL COMMENT '卡片名称',
    card_url     VARCHAR(512)   NOT NULL COMMENT '跳转地址,http/https',
    icon         VARCHAR(16) COMMENT '图标,emoji或单个字符,为空时前端取名称首字',
    background   VARCHAR(32) COMMENT '背景主题标识,前端预设渐变的key',
    description  VARCHAR(128) COMMENT '卡片描述,可为空',
    sort_order   INT            NOT NULL DEFAULT 0 COMMENT '排序,越小越前,拖拽后整体重写',
    create_user  BIGINT COMMENT '创建用户',
    update_user  BIGINT COMMENT '修改用户',
    create_time  DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time  DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    INDEX (user_id)
) COMMENT '导航卡片表';
