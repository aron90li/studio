package com.aron.studio.data.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 导航卡片，登录后的导航页使用，数据按用户隔离
 */
@Data
public class NavCardEntity {
    private Long id; // 自增主键,技术主键,不参与业务
    private Long cardId; // 卡片id,业务id,java使用Long,前端使用String
    private Long userId; // 所属用户id
    private String cardName; // 卡片名称
    private String cardUrl; // 跳转地址
    private String icon; // 图标,emoji或单个字符
    private String background; // 背景主题标识,前端预设
    private String description; // 卡片描述
    private Integer sortOrder; // 排序,越小越前
    private Long createUser; // 创建用户
    private Long updateUser; // 修改用户
    private LocalDateTime createTime; // 创建时间
    private LocalDateTime updateTime; // 修改时间
}
