package com.aron.studio.controller;

import com.aron.studio.data.Response;
import com.aron.studio.data.dto.nav.CreateNavCardDTO;
import com.aron.studio.data.dto.nav.DeleteNavCardDTO;
import com.aron.studio.data.dto.nav.ReorderNavCardsDTO;
import com.aron.studio.data.dto.nav.UpdateNavCardDTO;
import com.aron.studio.data.vo.NavCardVO;
import com.aron.studio.service.NavCardService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 登录后导航页的卡片管理，数据按当前登录用户隔离，普通用户即可调用，不需要管理员权限
 */
@Slf4j
@RestController
@RequestMapping("/api/nav")
public class NavCardController {

    @Autowired
    private NavCardService navCardService;

    /**
     * 获取当前用户的导航卡片列表
     */
    @GetMapping("/getNavCards")
    public Response<List<NavCardVO>> getNavCards() {
        try {
            return Response.success(navCardService.getNavCards());
        } catch (Exception e) {
            log.error("call getNavCards error: ", e);
            return Response.fail(e.getMessage());
        }
    }

    /**
     * 新增导航卡片
     */
    @PostMapping("/createNavCard")
    public Response<Map<String, String>> createNavCard(@RequestBody CreateNavCardDTO createNavCardDTO) {
        try {
            log.info("call createNavCard, params: {}", createNavCardDTO);
            String cardId = navCardService.createNavCard(createNavCardDTO);
            return Response.success(Map.of("cardId", cardId));
        } catch (Exception e) {
            log.error("call createNavCard error: ", e);
            return Response.fail(e.getMessage());
        }
    }

    /**
     * 修改导航卡片
     */
    @PostMapping("/updateNavCard")
    public Response<Integer> updateNavCard(@RequestBody UpdateNavCardDTO updateNavCardDTO) {
        try {
            log.info("call updateNavCard, params: {}", updateNavCardDTO);
            return Response.success(navCardService.updateNavCard(updateNavCardDTO));
        } catch (Exception e) {
            log.error("call updateNavCard error: ", e);
            return Response.fail(e.getMessage());
        }
    }

    /**
     * 拖拽排序，按传入的卡片顺序重写 sort_order
     */
    @PostMapping("/reorderNavCards")
    public Response<Integer> reorderNavCards(@RequestBody ReorderNavCardsDTO reorderNavCardsDTO) {
        try {
            log.info("call reorderNavCards, size: {}", reorderNavCardsDTO.getCardIds() == null ? 0 : reorderNavCardsDTO.getCardIds().size());
            return Response.success(navCardService.reorderNavCards(reorderNavCardsDTO.getCardIds()));
        } catch (Exception e) {
            log.error("call reorderNavCards error: ", e);
            return Response.fail(e.getMessage());
        }
    }

    /**
     * 删除导航卡片
     */
    @PostMapping("/deleteNavCard")
    public Response<Integer> deleteNavCard(@RequestBody DeleteNavCardDTO deleteNavCardDTO) {
        try {
            log.info("call deleteNavCard, cardId: {}", deleteNavCardDTO.getCardId());
            return Response.success(navCardService.deleteNavCard(deleteNavCardDTO.getCardId()));
        } catch (Exception e) {
            log.error("call deleteNavCard error: ", e);
            return Response.fail(e.getMessage());
        }
    }
}
