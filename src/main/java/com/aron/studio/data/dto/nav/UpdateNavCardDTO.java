package com.aron.studio.data.dto.nav;

import lombok.Data;

@Data
public class UpdateNavCardDTO {
    private String cardId; // 前端限制必传
    private String cardName;
    private String cardUrl;
    private String icon;
    private String background;
    private String description;
}
