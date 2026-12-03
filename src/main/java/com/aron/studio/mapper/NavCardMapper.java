package com.aron.studio.mapper;

import com.aron.studio.data.dao.UpdateNavCardDAO;
import com.aron.studio.data.entity.NavCardEntity;
import com.aron.studio.data.vo.NavCardVO;
import org.apache.ibatis.annotations.*;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 导航卡片，所有查询、修改、删除都带上 user_id，保证用户只能操作自己的数据
 * 排序用 sort_order，小的在前
 */
@Mapper
public interface NavCardMapper {

    @Insert("""
                INSERT INTO nav_card (card_id, user_id, card_name, card_url, icon, background, description, sort_order,
                                      create_user, update_user)
                VALUES (#{cardId}, #{userId}, #{cardName}, #{cardUrl}, #{icon}, #{background}, #{description}, #{sortOrder},
                        #{createUser}, #{updateUser})
            """)
    int insertNavCard(NavCardEntity navCardEntity);

    @Select("""
                SELECT
                        card_id      AS cardId,
                        user_id      AS userId,
                        card_name    AS cardName,
                        card_url     AS cardUrl,
                        icon         AS icon,
                        background   AS background,
                        description  AS description,
                        sort_order   AS sortOrder,
                        create_time  AS createTime,
                        update_time  AS updateTime
                FROM nav_card
                WHERE user_id = #{userId}
                ORDER BY sort_order ASC, create_time ASC
            """)
    List<NavCardVO> getNavCardsByUserId(@Param("userId") Long userId);

    /**
     * 当前用户已有的最大排序值，新建卡片时排在最后
     */
    @Select("""
                SELECT COALESCE(MAX(sort_order), -1) FROM nav_card WHERE user_id = #{userId}
            """)
    int getMaxSortOrder(@Param("userId") Long userId);

    @Update("""
                UPDATE nav_card
                SET card_name = #{dao.cardName}, card_url = #{dao.cardUrl}, icon = #{dao.icon},
                    background = #{dao.background}, description = #{dao.description},
                    update_user = #{currentUserId}, update_time = #{updateTime}
                WHERE card_id = #{dao.cardId} AND user_id = #{currentUserId}
            """)
    int updateNavCard(@Param("dao") UpdateNavCardDAO dao, @Param("currentUserId") Long currentUserId,
                      @Param("updateTime") LocalDateTime updateTime);

    @Update("""
                UPDATE nav_card
                SET sort_order = #{sortOrder}, update_user = #{userId}, update_time = #{updateTime}
                WHERE card_id = #{cardId} AND user_id = #{userId}
            """)
    int updateNavCardSortOrder(@Param("cardId") Long cardId, @Param("userId") Long userId,
                               @Param("sortOrder") int sortOrder, @Param("updateTime") LocalDateTime updateTime);

    @Delete("""
                DELETE FROM nav_card
                WHERE card_id = #{cardId} AND user_id = #{userId}
            """)
    int deleteNavCard(@Param("cardId") Long cardId, @Param("userId") Long userId);
}
