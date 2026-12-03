package com.aron.studio.service;

import com.aron.studio.data.dto.nav.CreateNavCardDTO;
import com.aron.studio.data.dto.nav.UpdateNavCardDTO;
import com.aron.studio.data.vo.NavCardVO;

import java.util.List;

public interface NavCardService {
    String createNavCard(CreateNavCardDTO createNavCardDTO);

    List<NavCardVO> getNavCards();

    int updateNavCard(UpdateNavCardDTO updateNavCardDTO);

    int deleteNavCard(String cardId);

    int reorderNavCards(List<String> cardIds);
}
