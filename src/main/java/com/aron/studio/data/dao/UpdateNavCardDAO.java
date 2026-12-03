package com.aron.studio.data.dao;

import lombok.Data;

@Data
public class UpdateNavCardDAO {
    private Long cardId;
    private String cardName;
    private String cardUrl;
    private String icon;
    private String background;
    private String description;
}
