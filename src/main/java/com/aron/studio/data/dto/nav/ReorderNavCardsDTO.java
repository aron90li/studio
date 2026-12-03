package com.aron.studio.data.dto.nav;

import lombok.Data;

import java.util.List;

/**
 * 拖拽排序：按数组顺序写入 sort_order，下标即顺序
 */
@Data
public class ReorderNavCardsDTO {
    private List<String> cardIds;
}
