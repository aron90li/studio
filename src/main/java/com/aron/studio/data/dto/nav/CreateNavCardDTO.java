package com.aron.studio.data.dto.nav;

import lombok.Data;

@Data
public class CreateNavCardDTO {
    private String cardName; // 前端限制必传
    private String cardUrl; // 前端限制必传,http/https
    private String icon; // 图标,可为空
    private String background; // 背景主题标识,可为空
    private String description; // 描述,可为空
    // private String userId; // 从token解析, 这里不需要
}
