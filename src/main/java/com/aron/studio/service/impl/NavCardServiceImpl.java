package com.aron.studio.service.impl;

import com.aron.studio.data.dao.UpdateNavCardDAO;
import com.aron.studio.data.dto.nav.CreateNavCardDTO;
import com.aron.studio.data.dto.nav.UpdateNavCardDTO;
import com.aron.studio.data.entity.NavCardEntity;
import com.aron.studio.data.vo.NavCardVO;
import com.aron.studio.mapper.NavCardMapper;
import com.aron.studio.service.NavCardService;
import com.aron.studio.util.CurrentUserUtil;
import com.aron.studio.util.SnowflakeIdGenerator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
public class NavCardServiceImpl implements NavCardService {

    // 字段长度限制和建表语句保持一致
    private static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_URL_LENGTH = 512;
    private static final int MAX_ICON_LENGTH = 16;
    private static final int MAX_BACKGROUND_LENGTH = 32;
    private static final int MAX_DESCRIPTION_LENGTH = 128;
    // 一次排序的卡片数量上限，防止异常请求
    private static final int MAX_CARD_COUNT = 500;

    @Autowired
    private NavCardMapper navCardMapper;

    @Autowired
    private SnowflakeIdGenerator snowflakeIdGenerator;

    @Autowired
    private CurrentUserUtil currentUserUtil;

    @Override
    public String createNavCard(CreateNavCardDTO createNavCardDTO) {
        Long currentUserId = currentUserUtil.getCurrentUserId().orElseThrow(() -> new SecurityException("未登录"));

        String cardName = checkName(createNavCardDTO.getCardName());
        String cardUrl = checkUrl(createNavCardDTO.getCardUrl());

        NavCardEntity navCardEntity = new NavCardEntity();
        navCardEntity.setCardId(snowflakeIdGenerator.nextId());
        navCardEntity.setUserId(currentUserId);
        navCardEntity.setCardName(cardName);
        navCardEntity.setCardUrl(cardUrl);
        navCardEntity.setIcon(trimToNull(createNavCardDTO.getIcon(), MAX_ICON_LENGTH));
        navCardEntity.setBackground(trimToNull(createNavCardDTO.getBackground(), MAX_BACKGROUND_LENGTH));
        navCardEntity.setDescription(trimToNull(createNavCardDTO.getDescription(), MAX_DESCRIPTION_LENGTH));
        // 新卡片排在最后
        navCardEntity.setSortOrder(navCardMapper.getMaxSortOrder(currentUserId) + 1);
        navCardEntity.setCreateUser(currentUserId);
        navCardEntity.setUpdateUser(currentUserId);

        navCardMapper.insertNavCard(navCardEntity);
        return String.valueOf(navCardEntity.getCardId());
    }

    @Override
    public List<NavCardVO> getNavCards() {
        Long currentUserId = currentUserUtil.getCurrentUserId().orElseThrow(() -> new SecurityException("未登录"));
        return navCardMapper.getNavCardsByUserId(currentUserId);
    }

    @Override
    public int updateNavCard(UpdateNavCardDTO updateNavCardDTO) {
        Long currentUserId = currentUserUtil.getCurrentUserId().orElseThrow(() -> new SecurityException("未登录"));

        if (!StringUtils.hasText(updateNavCardDTO.getCardId())) {
            throw new IllegalArgumentException("卡片id不能为空");
        }

        UpdateNavCardDAO dao = new UpdateNavCardDAO();
        dao.setCardId(parseCardId(updateNavCardDTO.getCardId()));
        dao.setCardName(checkName(updateNavCardDTO.getCardName()));
        dao.setCardUrl(checkUrl(updateNavCardDTO.getCardUrl()));
        dao.setIcon(trimToNull(updateNavCardDTO.getIcon(), MAX_ICON_LENGTH));
        dao.setBackground(trimToNull(updateNavCardDTO.getBackground(), MAX_BACKGROUND_LENGTH));
        dao.setDescription(trimToNull(updateNavCardDTO.getDescription(), MAX_DESCRIPTION_LENGTH));

        int cnt = navCardMapper.updateNavCard(dao, currentUserId, LocalDateTime.now());
        if (cnt == 0) {
            // SQL 带了 user_id 条件, 查不到说明卡片不存在或者不属于当前用户
            throw new IllegalArgumentException("卡片不存在或无权操作");
        }
        return cnt;
    }

    @Override
    public int deleteNavCard(String cardId) {
        Long currentUserId = currentUserUtil.getCurrentUserId().orElseThrow(() -> new SecurityException("未登录"));

        if (!StringUtils.hasText(cardId)) {
            throw new IllegalArgumentException("卡片id不能为空");
        }

        int cnt = navCardMapper.deleteNavCard(parseCardId(cardId), currentUserId);
        if (cnt == 0) {
            throw new IllegalArgumentException("卡片不存在或无权操作");
        }
        return cnt;
    }

    /**
     * 按前端拖拽后的顺序整体重写 sort_order，下标即顺序
     * 批量更新放在同一个事务里，避免出现半套顺序
     */
    @Override
    @Transactional
    public int reorderNavCards(List<String> cardIds) {
        Long currentUserId = currentUserUtil.getCurrentUserId().orElseThrow(() -> new SecurityException("未登录"));

        if (cardIds == null || cardIds.isEmpty()) {
            throw new IllegalArgumentException("排序数据不能为空");
        }
        if (cardIds.size() > MAX_CARD_COUNT) {
            throw new IllegalArgumentException("一次最多排序" + MAX_CARD_COUNT + "个卡片");
        }

        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < cardIds.size(); i++) {
            String cardId = cardIds.get(i);
            if (!StringUtils.hasText(cardId)) {
                throw new IllegalArgumentException("卡片id不能为空");
            }
            int cnt = navCardMapper.updateNavCardSortOrder(parseCardId(cardId), currentUserId, i, now);
            if (cnt == 0) {
                // 带了 user_id 条件，查不到说明卡片不存在或者不属于当前用户
                throw new IllegalArgumentException("卡片不存在或无权操作");
            }
        }
        return cardIds.size();
    }

    /**
     * id 是前端传来的字符串，非法值直接给业务提示，不要把 NumberFormatException 抛给前端
     */
    private Long parseCardId(String cardId) {
        try {
            return Long.valueOf(cardId.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("卡片id不合法");
        }
    }

    private String checkName(String cardName) {
        if (!StringUtils.hasText(cardName)) {
            throw new IllegalArgumentException("导航名称不能为空");
        }
        String value = cardName.trim();
        if (value.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("导航名称不能超过" + MAX_NAME_LENGTH + "个字符");
        }
        return value;
    }

    /**
     * 前端已经补全 http 前缀, 这里再做一次兜底, 避免存入无法跳转的地址
     */
    private String checkUrl(String cardUrl) {
        if (!StringUtils.hasText(cardUrl)) {
            throw new IllegalArgumentException("导航地址不能为空");
        }
        String value = cardUrl.trim();
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            value = "https://" + value;
        }
        if (value.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException("导航地址不能超过" + MAX_URL_LENGTH + "个字符");
        }
        return value;
    }

    private String trimToNull(String value, int maxLength) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException("内容过长, 最多" + maxLength + "个字符");
        }
        return trimmed;
    }
}
